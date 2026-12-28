package main

import (
	"context"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"time"
)

const replyLifetime = 15 * time.Minute
const replyLimit = 100

type notificationReply struct {
	ID        string    `json:"id"`
	NoticeKey string    `json:"noticeKey"`
	Client    string    `json:"client,omitempty"`
	Token     string    `json:"token,omitempty"`
	Text      string    `json:"text,omitempty"`
	Status    string    `json:"status"`
	Created   time.Time `json:"created"`
	Expires   time.Time `json:"expires"`
}

type replyQueue struct {
	mu      sync.Mutex
	path    string
	items   []notificationReply
	changed chan struct{}
}

// The queue persists pending messages across restarts and drops message text once delivery ends.
func newReplyQueue(path string) (*replyQueue, error) {
	q := &replyQueue{path: path, changed: make(chan struct{})}
	data, err := os.ReadFile(path)
	if err == nil {
		err = json.Unmarshal(data, &q.items)
	}
	if err != nil && !errors.Is(err, os.ErrNotExist) {
		return nil, fmt.Errorf("read notification reply queue: %w", err)
	}
	if err := q.prune(); err != nil {
		return nil, err
	}
	return q, nil
}

func validReplyID(id string) bool {
	value, err := hex.DecodeString(id)
	return err == nil && len(value) == 16 && strings.ToLower(id) == id
}

func (q *replyQueue) save(next []notificationReply) error {
	encoded, err := json.Marshal(next)
	if err != nil {
		return err
	}
	file, err := os.CreateTemp(filepath.Dir(q.path), ".replies-")
	if err != nil {
		return err
	}
	defer os.Remove(file.Name())
	_, writeErr := file.Write(encoded)
	if err := errors.Join(writeErr, file.Sync(), file.Close()); err != nil {
		return err
	}
	if err := os.Rename(file.Name(), q.path); err != nil {
		return err
	}
	q.items = next
	close(q.changed)
	q.changed = make(chan struct{})
	return nil
}

func (q *replyQueue) prune() error {
	now := time.Now()
	var next []notificationReply
	changed := false
	for _, item := range q.items {
		if now.Sub(item.Created) > 24*time.Hour {
			changed = true
			continue
		}
		if item.Status == "queued" && !now.Before(item.Expires) {
			item.Status, item.Text, item.Token = "expired", "", ""
			changed = true
		}
		next = append(next, item)
	}
	if changed {
		return q.save(next)
	}
	return nil
}

func (q *replyQueue) expirePeriodically(ctx context.Context) {
	ticker := time.NewTicker(time.Minute)
	defer ticker.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
			q.mu.Lock()
			_ = q.prune()
			q.mu.Unlock()
		}
	}
}

var errQueueFull = errors.New("The reply queue is full. Wait for the phone to reconnect.")

func (q *replyQueue) enqueue(item notificationReply) error {
	q.mu.Lock()
	defer q.mu.Unlock()
	if err := q.prune(); err != nil {
		return err
	}
	for _, existing := range q.items {
		if existing.ID == item.ID {
			if existing.NoticeKey != item.NoticeKey || existing.Client != item.Client ||
				(existing.Status == "queued" && existing.Text != item.Text) {
				return errors.New("This reply ID is already in use.")
			}
			return nil
		}
	}
	next := slices.Clone(q.items)
	if len(next) >= replyLimit {
		oldest := slices.IndexFunc(next, func(r notificationReply) bool { return r.Status != "queued" })
		if oldest < 0 {
			return errQueueFull
		}
		next = slices.Delete(next, oldest, oldest+1)
	}
	return q.save(append(next, item))
}

func (q *replyQueue) next(ctx context.Context, client string) (notificationReply, error) {
	for ctx.Err() == nil {
		q.mu.Lock()
		if err := q.prune(); err != nil {
			q.mu.Unlock()
			return notificationReply{}, err
		}
		for _, item := range q.items {
			if item.Client == client && item.Status == "queued" {
				q.mu.Unlock()
				return item, nil
			}
		}
		changed := q.changed
		q.mu.Unlock()
		select {
		case <-ctx.Done():
		case <-changed:
		}
	}
	return notificationReply{}, ctx.Err()
}

var errReplyMissing = errors.New("Reply not found.")

func (q *replyQueue) complete(id, client, status string) error {
	q.mu.Lock()
	defer q.mu.Unlock()
	for i, item := range q.items {
		if item.ID == id && item.Client == client {
			if item.Status != "queued" && item.Status != "expired" {
				return nil
			}
			next := slices.Clone(q.items)
			next[i].Status, next[i].Text, next[i].Token = status, "", ""
			return q.save(next)
		}
	}
	return errReplyMissing
}

func (q *replyQueue) recent() []notificationReply {
	q.mu.Lock()
	defer q.mu.Unlock()
	list := make([]notificationReply, 0, len(q.items))
	for _, item := range q.items {
		item.Text, item.Client, item.Token = "", "", ""
		list = append(list, item)
	}
	return list
}

func (a *app) queueNotificationReply(w http.ResponseWriter, r *http.Request) {
	var form struct {
		ID        string `json:"id"`
		NoticeKey string `json:"noticeKey"`
		Token     string `json:"token"`
		Text      string `json:"text"`
	}
	if err := readJSON(w, r, 16<<10, &form); err != nil || !validReplyID(form.ID) ||
		strings.TrimSpace(form.Text) == "" || len(form.Text) > 4096 {
		http.Error(w, "Enter a reply of up to 4096 bytes.", http.StatusBadRequest)
		return
	}
	a.phoneMu.Lock()
	var target notice
	for _, item := range a.notices {
		if item.Key == form.NoticeKey && item.ReplyToken == form.Token {
			target = item
			break
		}
	}
	a.phoneMu.Unlock()
	if target.ReplyToken == "" || target.ReplyClient == "" {
		http.Error(w, "This notification changed or no longer offers Reply.", http.StatusConflict)
		return
	}
	now := time.Now().UTC()
	item := notificationReply{ID: form.ID, NoticeKey: target.Key, Client: target.ReplyClient, Token: target.ReplyToken,
		Text: form.Text, Status: "queued", Created: now, Expires: now.Add(replyLifetime)}
	if err := a.replies.enqueue(item); err != nil {
		status := http.StatusInternalServerError
		message := "Could not save the reply on Fedora."
		if errors.Is(err, errQueueFull) {
			status, message = http.StatusTooManyRequests, err.Error()
		}
		http.Error(w, message, status)
		return
	}
	writeJSON(w, http.StatusAccepted, map[string]string{"id": form.ID})
}

func (a *app) nextNotificationReply(w http.ResponseWriter, r *http.Request) {
	client := r.Header.Get("X-OwnLink-Client")
	if !validReplyID(client) {
		http.Error(w, "Invalid reply client.", http.StatusBadRequest)
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 20*time.Second)
	defer cancel()
	item, err := a.replies.next(ctx, client)
	if errors.Is(err, context.DeadlineExceeded) || errors.Is(err, context.Canceled) {
		w.WriteHeader(http.StatusNoContent)
		return
	}
	if err != nil {
		http.Error(w, "Could not load replies.", http.StatusInternalServerError)
		return
	}
	writeJSON(w, http.StatusOK, item)
}

func (a *app) notificationReplyResult(w http.ResponseWriter, r *http.Request) {
	client, id := r.Header.Get("X-OwnLink-Client"), r.PathValue("id")
	var form struct{ Status string }
	if !validReplyID(client) || !validReplyID(id) || readJSON(w, r, 1024, &form) != nil ||
		!slices.Contains([]string{"sent", "changed", "locked", "failed", "uncertain", "disabled"}, form.Status) {
		http.Error(w, "Invalid reply result.", http.StatusBadRequest)
		return
	}
	if err := a.replies.complete(id, client, form.Status); err != nil {
		if errors.Is(err, errReplyMissing) {
			http.Error(w, err.Error(), http.StatusNotFound)
		} else {
			http.Error(w, "Could not save the result.", http.StatusInternalServerError)
		}
		return
	}
	w.WriteHeader(http.StatusNoContent)
}
