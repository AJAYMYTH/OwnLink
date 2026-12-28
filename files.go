package main

import (
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"mime"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"time"
	"unicode"
	"unicode/utf8"
)

const (
	maxFileSize = 512 << 20
	shelfQuota  = 4 << 30
	shelfLimit  = 100
)

type sharedFile struct {
	ID   string    `json:"id"`
	Name string    `json:"name"`
	Size int64     `json:"size"`
	Time time.Time `json:"time"`
}

type fileShelf struct {
	dir    string
	upload chan struct{}
}

func newFileShelf(dir string) (fileShelf, error) {
	s := fileShelf{dir: dir, upload: make(chan struct{}, 1)}
	if err := os.MkdirAll(dir, 0700); err != nil {
		return s, err
	}
	entries, err := os.ReadDir(dir)
	if err != nil {
		return s, err
	}
	for _, entry := range entries {
		if entry.IsDir() && strings.HasPrefix(entry.Name(), ".upload-") {
			if err := os.RemoveAll(filepath.Join(dir, entry.Name())); err != nil {
				return s, err
			}
		}
	}
	return s, nil
}

func validFileID(id string) bool {
	b, err := hex.DecodeString(id)
	return err == nil && len(b) == 16
}

func (s *fileShelf) lookup(id string) (sharedFile, error) {
	var item sharedFile
	if !validFileID(id) {
		return item, os.ErrNotExist
	}
	meta, err := os.ReadFile(filepath.Join(s.dir, id, "meta.json"))
	if err != nil {
		return item, err
	}
	return item, json.Unmarshal(meta, &item)
}

func (s *fileShelf) list() ([]sharedFile, error) {
	entries, err := os.ReadDir(s.dir)
	if err != nil {
		return nil, err
	}
	items := make([]sharedFile, 0, len(entries))
	for _, entry := range entries {
		if !entry.IsDir() || !validFileID(entry.Name()) {
			continue
		}
		item, err := s.lookup(entry.Name())
		if errors.Is(err, os.ErrNotExist) {
			continue
		}
		if err != nil {
			return nil, err
		}
		items = append(items, item)
	}
	sort.Slice(items, func(i, j int) bool { return items[i].Time.After(items[j].Time) })
	return items, nil
}

func (s *fileShelf) listHTTP(w http.ResponseWriter, _ *http.Request) {
	items, err := s.list()
	if err != nil {
		http.Error(w, "Could not list files.", http.StatusInternalServerError)
		return
	}
	writeJSON(w, http.StatusOK, items)
}

func (s *fileShelf) download(w http.ResponseWriter, r *http.Request) {
	item, err := s.lookup(r.PathValue("id"))
	if err != nil {
		http.NotFound(w, r)
		return
	}
	f, err := os.Open(filepath.Join(s.dir, r.PathValue("id"), "data"))
	if err != nil {
		http.NotFound(w, r)
		return
	}
	defer f.Close()
	w.Header().Set("Content-Type", "application/octet-stream")
	w.Header().Set("Content-Disposition", mime.FormatMediaType("attachment", map[string]string{"filename": item.Name}))
	http.ServeContent(w, r, item.Name, item.Time, f)
}

func (s *fileShelf) remove(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	if !validFileID(id) {
		http.NotFound(w, r)
		return
	}
	if err := os.RemoveAll(filepath.Join(s.dir, id)); err != nil {
		http.Error(w, "Could not remove the file.", http.StatusInternalServerError)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func storeFile(w http.ResponseWriter, r *http.Request, shelf *fileShelf) {
	name, err := url.PathUnescape(r.Header.Get("X-OwnLink-Filename"))
	name = strings.TrimSpace(name)
	if err != nil || !utf8.ValidString(name) || len(name) == 0 || len(name) > 255 ||
		name == "." || name == ".." || strings.ContainsAny(name, "/\\") ||
		strings.ContainsFunc(name, unicode.IsControl) {
		http.Error(w, "Use a filename between 1 and 255 bytes.", http.StatusBadRequest)
		return
	}
	select {
	case shelf.upload <- struct{}{}:
		defer func() { <-shelf.upload }()
	default:
		http.Error(w, "A file is already uploading in this direction.", http.StatusTooManyRequests)
		return
	}
	existing, err := shelf.list()
	if err != nil {
		http.Error(w, "Could not check available file storage.", http.StatusInternalServerError)
		return
	}
	remaining := int64(shelfQuota)
	for _, item := range existing {
		remaining -= item.Size
	}
	if len(existing) >= shelfLimit || remaining <= 0 {
		http.Error(w, "File storage is full. Remove a file from the Fedora dashboard.", http.StatusInsufficientStorage)
		return
	}
	limit := min(int64(maxFileSize), remaining)
	if r.ContentLength > limit {
		fileLimitError(w, limit)
		return
	}
	item, err := shelf.store(name, http.MaxBytesReader(w, r.Body, limit))
	var tooLarge *http.MaxBytesError
	if errors.As(err, &tooLarge) {
		fileLimitError(w, limit)
		return
	}
	if err != nil {
		http.Error(w, "Could not save the file.", http.StatusInternalServerError)
		return
	}
	writeJSON(w, http.StatusCreated, item)
}

func fileLimitError(w http.ResponseWriter, limit int64) {
	if limit < maxFileSize {
		http.Error(w, "Remove a file to make room on Fedora.", http.StatusInsufficientStorage)
		return
	}
	http.Error(w, "Maximum file size is 512 MiB.", http.StatusRequestEntityTooLarge)
}

func (s *fileShelf) store(name string, body io.Reader) (sharedFile, error) {
	item := sharedFile{Name: name, Time: time.Now().UTC()}
	id, err := randomID(16)
	if err != nil {
		return item, err
	}
	item.ID = id
	temp, err := os.MkdirTemp(s.dir, ".upload-")
	if err != nil {
		return item, err
	}
	defer os.RemoveAll(temp)
	f, err := os.OpenFile(filepath.Join(temp, "data"), os.O_CREATE|os.O_WRONLY|os.O_EXCL, 0600)
	if err != nil {
		return item, err
	}
	item.Size, err = io.Copy(f, body)
	if err != nil {
		_ = f.Close()
		return item, err
	}
	if err := errors.Join(f.Sync(), f.Close()); err != nil {
		return item, err
	}
	meta, err := json.Marshal(item)
	if err != nil {
		return item, err
	}
	if err := os.WriteFile(filepath.Join(temp, "meta.json"), meta, 0600); err != nil {
		return item, err
	}
	return item, os.Rename(temp, filepath.Join(s.dir, id))
}
