package main

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"testing"
	"time"
)

func TestNotificationReplySurvivesAnInterruptedConnection(t *testing.T) {
	a := testApp(t)
	phone := a.phoneHandler()
	desktop := a.desktopHandler("127.0.0.1:47655")
	client, other := strings.Repeat("a", 32), strings.Repeat("b", 32)
	token, id := strings.Repeat("c", 64), strings.Repeat("d", 32)
	const message = "Synthetic reply for testing"
	const key = "notification-key"

	request := func(handler http.Handler, method, target string, data any, replyClient string, authorized bool) *httptest.ResponseRecorder {
		t.Helper()
		body, err := json.Marshal(data)
		if err != nil {
			t.Fatal(err)
		}
		r := httptest.NewRequest(method, target, strings.NewReader(string(body)))
		if authorized {
			r.Header.Set("Authorization", "Bearer "+a.key)
			r.Header.Set("X-OwnLink-Client", replyClient)
			r.Header.Set("Origin", "http://127.0.0.1:47655")
			r.Header.Set("X-OwnLink-Desktop", "1")
			r.AddCookie(&http.Cookie{Name: "ownlink_desktop", Value: a.desktopKey})
		}
		ctx, cancel := context.WithTimeout(r.Context(), 40*time.Millisecond)
		defer cancel()
		w := httptest.NewRecorder()
		handler.ServeHTTP(w, r.WithContext(ctx))
		return w
	}
	publish := func(revision string) {
		checkStatus(t, request(phone, "POST", "/v1/notifications", map[string]string{
			"key": key, "app": "Messaging Test", "title": "Synthetic notification", "replyToken": revision, "replyClient": client,
		}, client, true), 204)
	}
	publish(token)
	form := map[string]string{"id": id, "noticeKey": key, "token": token, "text": message}
	target := "http://127.0.0.1:47655/local/replies"
	checkStatus(t, request(desktop, "POST", target, form, "", false), 403)
	checkStatus(t, request(desktop, "POST", target, form, "", true), 202)
	checkStatus(t, request(desktop, "POST", target, form, "", true), 202)
	if pending := a.replies.recent(); len(pending) != 1 || pending[0].Status != "queued" || pending[0].Text != "" {
		t.Fatalf("unexpected queue preview: %+v", pending)
	}

	// Reload the persisted queue as if Fedora restarted while the phone was offline.
	reloaded, err := newReplyQueue(a.replies.path)
	if err != nil {
		t.Fatal(err)
	}
	a.replies = reloaded
	checkStatus(t, request(phone, "GET", "/v1/replies/next", nil, client, false), 401)
	checkStatus(t, request(phone, "GET", "/v1/replies/next", nil, other, true), 204)
	for i := 0; i < 2; i++ {
		w := request(phone, "GET", "/v1/replies/next", nil, client, true)
		checkStatus(t, w, 200)
		var pending notificationReply
		if err := json.Unmarshal(w.Body.Bytes(), &pending); err != nil || pending.ID != id ||
			pending.Text != message || pending.Token != token || pending.Client != client {
			t.Fatalf("unexpected pending reply %+v, error %v", pending, err)
		}
	}

	result := "/v1/replies/" + id + "/result"
	checkStatus(t, request(phone, "POST", result, map[string]string{"status": "sent"}, other, true), 404)
	checkStatus(t, request(phone, "POST", result, map[string]string{"status": "sent"}, client, true), 204)
	checkStatus(t, request(phone, "POST", result, map[string]string{"status": "sent"}, client, true), 204)
	checkStatus(t, request(phone, "GET", "/v1/replies/next", nil, client, true), 204)
	data, err := os.ReadFile(a.replies.path)
	if err != nil || strings.Contains(string(data), message) || !strings.Contains(string(data), `"status":"sent"`) {
		t.Fatal("a completed reply must retain its status and discard the text")
	}
	publish(strings.Repeat("e", 64))
	checkStatus(t, request(desktop, "POST", target, form, "", true), 409)
}

func TestReplyLongPollWakesAndExpiredTextIsCleared(t *testing.T) {
	a := testApp(t)
	client := strings.Repeat("a", 32)
	result := make(chan notificationReply, 1)
	ctx, cancel := context.WithTimeout(context.Background(), time.Second)
	defer cancel()
	go func() {
		item, _ := a.replies.next(ctx, client)
		result <- item
	}()
	now := time.Now()
	pending := notificationReply{ID: strings.Repeat("1", 32), Client: client, Status: "queued",
		Text: "Synthetic text", Created: now, Expires: now.Add(time.Minute)}
	if err := a.replies.enqueue(pending); err != nil {
		t.Fatal(err)
	}
	if item := <-result; item.ID != pending.ID {
		t.Fatal("long poll did not wake for the queued reply")
	}
	expired := notificationReply{ID: strings.Repeat("2", 32), Client: client, Status: "queued",
		Text: "Old synthetic text", Created: now.Add(-20 * time.Minute), Expires: now.Add(-time.Minute)}
	if err := a.replies.enqueue(expired); err != nil {
		t.Fatal(err)
	}
	reloaded, err := newReplyQueue(a.replies.path)
	if err != nil {
		t.Fatal(err)
	}
	if item := reloaded.items[1]; item.Status != "expired" || item.Text != "" {
		t.Fatalf("expired reply retained its pending payload: %+v", item)
	}
}
