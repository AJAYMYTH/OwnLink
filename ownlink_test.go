package main

import (
	"bytes"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"
)

func testApp(t *testing.T) *app {
	t.Helper()
	root := t.TempDir()
	inbox, err := newFileShelf(filepath.Join(root, "inbox"))
	if err != nil {
		t.Fatal(err)
	}
	outbox, err := newFileShelf(filepath.Join(root, "outbox"))
	if err != nil {
		t.Fatal(err)
	}
	replies, err := newReplyQueue(filepath.Join(root, "replies.json"))
	if err != nil {
		t.Fatal(err)
	}
	return &app{
		key: "phone-key", desktopKey: "desktop-key", inbox: inbox, outbox: outbox, replies: replies,
		alerts: make(chan desktopAlert, 4), telephony: &telephony{},
		directory: directoryStore{path: filepath.Join(root, "phone-directory.json")},
	}
}

func TestPhoneAndDesktopFlows(t *testing.T) {
	a := testApp(t)
	phone := a.phoneHandler()
	desktop := a.desktopHandler("127.0.0.1:47655")
	var cookie *http.Cookie

	mobile := func(method, path, body string, auth bool) *httptest.ResponseRecorder {
		r := httptest.NewRequest(method, path, strings.NewReader(body))
		if auth {
			r.Header.Set("Authorization", "Bearer "+a.key)
		}
		r.Header.Set("X-OwnLink-Filename", "holiday%20%E2%98%80.txt")
		w := httptest.NewRecorder()
		phone.ServeHTTP(w, r)
		return w
	}
	local := func(method, path, body string, csrf bool) *httptest.ResponseRecorder {
		r := httptest.NewRequest(method, "http://127.0.0.1:47655"+path, strings.NewReader(body))
		if cookie != nil {
			r.AddCookie(cookie)
		}
		if csrf {
			r.Header.Set("Origin", "http://127.0.0.1:47655")
			r.Header.Set("X-OwnLink-Desktop", "1")
		}
		r.Header.Set("X-OwnLink-Filename", "fedora.txt")
		w := httptest.NewRecorder()
		desktop.ServeHTTP(w, r)
		return w
	}

	checkStatus(t, mobile("GET", "/v1/status", "", false), 401)
	checkStatus(t, mobile("GET", "/v1/status", "", true), 200)
	checkStatus(t, mobile("GET", "/local/setup", "", true), 404)
	checkStatus(t, local("GET", "/local/setup", "", false), 401)
	checkStatus(t, local("POST", "/local/login", `{"key":"desktop-key"}`, false), 403)
	login := local("POST", "/local/login", `{"key":"desktop-key"}`, true)
	checkStatus(t, login, 204)
	cookie = login.Result().Cookies()[0]
	if !cookie.HttpOnly || cookie.SameSite != http.SameSiteStrictMode {
		t.Fatal("desktop session cookie lacks browser protections")
	}
	checkStatus(t, local("GET", "/local/setup", "", true), 200)

	directory := `{"contacts":[{"name":"Test contact","number":"5550100"}],"recent":[{"number":"5550101","kind":"Incoming","time":10}]}`
	checkStatus(t, mobile("POST", "/v1/directory", directory, false), 401)
	checkStatus(t, mobile("POST", "/v1/directory", directory, true), 204)
	path := a.directory.path
	info, err := os.Stat(path)
	if err != nil {
		t.Fatal(err)
	}
	if info.Mode().Perm() != 0600 {
		t.Fatalf("phone directory mode = %o, want 0600", info.Mode().Perm())
	}
	saved := a.directory.snapshot()
	restored := directoryStore{path: path}
	if err := restored.load(); err != nil {
		t.Fatal(err)
	}
	copy := restored.snapshot()
	if !copy.Imported || !slices.Equal(saved.Contacts, copy.Contacts) || !slices.Equal(saved.Recent, copy.Recent) {
		t.Fatal("the contacts and recent calls should survive service restart")
	}
	t.Run("phone status and clear saved copy", func(t *testing.T) {
		status := func(want bool) {
			t.Helper()
			response := mobile("GET", "/v1/status", "", true)
			checkStatus(t, response, 200)
			var data map[string]any
			if err := json.Unmarshal(response.Body.Bytes(), &data); err != nil || data["directoryImported"] != want {
				t.Fatalf("directoryImported = %v, want %v (decode error %v)", data["directoryImported"], want, err)
			}
		}
		status(true)
		checkStatus(t, local("DELETE", "/local/directory", "", false), 403)
		checkStatus(t, local("DELETE", "/local/directory", "", true), 204)
		status(false)
		if _, err := os.Stat(path); !errors.Is(err, os.ErrNotExist) {
			t.Fatalf("cleared data still on disk or inaccessible: %v", err)
		}
		cleared := directoryStore{path: path}
		if err := cleared.load(); err != nil || cleared.snapshot().Imported {
			t.Fatalf("cleared data returned after restart: %v", err)
		}
		checkStatus(t, mobile("POST", "/v1/directory", `{"contacts":[{"name":"Test contact","number":"5550100"}],"recent":[]}`, true), 204)
		status(true)
		if snapshot := a.directory.snapshot(); len(snapshot.Contacts) != 1 || len(snapshot.Recent) != 0 {
			t.Fatal("contacts-only import should work with call history denied")
		}
	})

	message := `{"key":"android-id","app":"Messages","title":"Test","body":"hello"}`
	checkStatus(t, mobile("POST", "/v1/notifications", message, true), 204)
	checkStatus(t, mobile("POST", "/v1/notifications", message, true), 204)
	if len(a.alerts) != 1 || len(a.notices) != 1 {
		t.Fatal("duplicate notification was shown")
	}
	checkStatus(t, local("POST", "/local/notices/clear", "", false), 403)
	checkStatus(t, local("POST", "/local/notices/clear", "", true), 204)

	received := mobile("POST", "/v1/inbox", "sent by phone", true)
	checkStatus(t, received, 201)
	item := returnedFile(t, received)
	if item.Name != "holiday ☀.txt" {
		t.Fatalf("unexpected filename %q", item.Name)
	}
	download := local("GET", "/local/inbox/"+item.ID, "", false)
	checkStatus(t, download, 200)
	if download.Body.String() != "sent by phone" || !strings.HasPrefix(download.Header().Get("Content-Disposition"), "attachment") {
		t.Fatal("desktop download did not preserve file bytes and attachment disposition")
	}
	checkStatus(t, local("DELETE", "/local/inbox/"+item.ID, "", true), 204)
	checkStatus(t, local("GET", "/local/inbox/"+item.ID, "", false), 404)

	sent := local("POST", "/local/outbox", "sent by Fedora", true)
	checkStatus(t, sent, 201)
	item = returnedFile(t, sent)
	checkStatus(t, mobile("GET", "/v1/outbox", "", true), 200)
	download = mobile("GET", "/v1/outbox/"+item.ID, "", true)
	checkStatus(t, download, 200)
	if download.Body.String() != "sent by Fedora" {
		t.Fatal("phone download did not preserve file bytes")
	}
}

func checkStatus(t *testing.T, w *httptest.ResponseRecorder, status int) {
	t.Helper()
	if w.Code != status {
		t.Fatalf("status %d, expected %d, response %q", w.Code, status, w.Body.String())
	}
}

func returnedFile(t *testing.T, w *httptest.ResponseRecorder) sharedFile {
	t.Helper()
	var item sharedFile
	if err := json.Unmarshal(w.Body.Bytes(), &item); err != nil {
		t.Fatal(err)
	}
	return item
}

type interruptedFile struct{}

func (interruptedFile) Read([]byte) (int, error) {
	return 0, errors.New("transfer interrupted")
}

func TestInterruptedUploadIsNotPublished(t *testing.T) {
	a := testApp(t)
	data := io.MultiReader(bytes.NewBufferString("partial content"), interruptedFile{})
	r := httptest.NewRequest("POST", "/v1/inbox", data)
	r.Header.Set("Authorization", "Bearer "+a.key)
	r.Header.Set("X-OwnLink-Filename", "test.txt")
	w := httptest.NewRecorder()
	a.phoneHandler().ServeHTTP(w, r)
	checkStatus(t, w, 500)
	items, err := a.inbox.list()
	if err != nil || len(items) != 0 {
		t.Fatalf("failed upload should not be listed: %+v, %v", items, err)
	}
}
