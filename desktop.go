package main

import (
	"crypto/subtle"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"net/http"
	"strings"
	"time"
)

type notice struct {
	Key         string    `json:"key"`
	App         string    `json:"app"`
	Title       string    `json:"title"`
	Body        string    `json:"body"`
	Time        time.Time `json:"time"`
	ReplyToken  string    `json:"replyToken,omitempty"`
	ReplyClient string    `json:"-"`
}

func secureHeaders(w http.ResponseWriter) {
	w.Header().Set("Cache-Control", "no-store")
	w.Header().Set("Content-Security-Policy", "default-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'")
	w.Header().Set("Cross-Origin-Resource-Policy", "same-origin")
	w.Header().Set("X-Content-Type-Options", "nosniff")
	w.Header().Set("Referrer-Policy", "no-referrer")
}

func writeJSON(w http.ResponseWriter, status int, value any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(value)
}

func readJSON(w http.ResponseWriter, r *http.Request, maxSize int64, dst any) error {
	decoder := json.NewDecoder(http.MaxBytesReader(w, r.Body, maxSize))
	if err := decoder.Decode(dst); err != nil {
		return err
	}
	if err := decoder.Decode(new(any)); err != io.EOF {
		return errors.New("expected one JSON value")
	}
	return nil
}

func (a *app) receiveNotice(w http.ResponseWriter, r *http.Request) {
	var payload struct {
		notice
		Client string `json:"replyClient"`
		Quiet  bool   `json:"quiet"`
	}
	err := readJSON(w, r, 16<<10, &payload)
	n := payload.notice
	if err != nil || len(n.Key) == 0 || len(n.Key) > 128 ||
		len(n.App) == 0 || len(n.App) > 512 || len(n.Title) > 1024 || len(n.Body) > 8192 {
		http.Error(w, "Invalid notification.", http.StatusBadRequest)
		return
	}
	if n.ReplyToken != "" {
		if token, err := hex.DecodeString(n.ReplyToken); err != nil || len(token) != 32 || !validReplyID(payload.Client) {
			http.Error(w, "Invalid notification reply target.", http.StatusBadRequest)
			return
		}
		n.ReplyClient = payload.Client
	}
	n.Time = time.Now().UTC()
	showAlert := true
	a.phoneMu.Lock()
	for i, old := range a.notices {
		if n.Key != old.Key {
			continue
		}
		if n.App == old.App && n.Title == old.Title && n.Body == old.Body {
			if n.ReplyToken == old.ReplyToken && n.ReplyClient == old.ReplyClient {
				a.phoneMu.Unlock()
				w.WriteHeader(http.StatusNoContent)
				return
			}
			n.Time = old.Time
			a.notices[i] = n
			showAlert = false
			break
		}
		a.notices = append(a.notices[:i], a.notices[i+1:]...)
		break
	}
	if showAlert {
		a.notices = append([]notice{n}, a.notices...)
		if len(a.notices) > 50 {
			a.notices = a.notices[:50]
		}
	}
	a.phoneMu.Unlock()
	title := n.App
	if n.Title != "" && n.Title != n.App {
		title += " · " + n.Title
	}
	if showAlert && !payload.Quiet {
		a.queueAlert(desktopAlert{title: title, body: n.Body, icon: "smartphone",
			replyKey: n.Key, replyToken: n.ReplyToken})
	}
	w.WriteHeader(http.StatusNoContent)
}

func (a *app) alert(title, body, icon string) {
	a.queueAlert(desktopAlert{title: title, body: body, icon: icon})
}

func (a *app) desktopHandler(host string) http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("POST /local/login", a.desktopLogin)
	mux.HandleFunc("GET /local/setup", func(w http.ResponseWriter, _ *http.Request) {
		writeJSON(w, http.StatusOK, map[string]string{"key": a.key})
	})
	mux.HandleFunc("GET /local/status", a.desktopStatus)
	mux.HandleFunc("POST /local/replies", a.queueNotificationReply)
	mux.HandleFunc("GET /local/directory", a.desktopDirectory)
	mux.HandleFunc("DELETE /local/directory", a.clearDirectory)
	mux.HandleFunc("GET /local/pair", a.pairingHTTP)
	mux.HandleFunc("POST /local/pair", a.pairingHTTP)
	mux.HandleFunc("DELETE /local/pair", a.pairingHTTP)
	mux.HandleFunc("POST /local/notices/clear", func(w http.ResponseWriter, _ *http.Request) {
		a.phoneMu.Lock()
		a.notices = nil
		a.phoneMu.Unlock()
		w.WriteHeader(http.StatusNoContent)
	})
	mux.HandleFunc("GET /local/inbox", a.inbox.listHTTP)
	mux.HandleFunc("GET /local/inbox/{id}", a.inbox.download)
	mux.HandleFunc("DELETE /local/inbox/{id}", a.inbox.remove)
	mux.HandleFunc("GET /local/outbox", a.outbox.listHTTP)
	mux.HandleFunc("GET /local/outbox/{id}", a.outbox.download)
	mux.HandleFunc("DELETE /local/outbox/{id}", a.outbox.remove)
	mux.HandleFunc("POST /local/outbox", func(w http.ResponseWriter, r *http.Request) {
		storeFile(w, r, &a.outbox)
	})
	mux.HandleFunc("POST /local/calls", a.telephony.actionHTTP)
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		secureHeaders(w)
		if r.Host != host {
			http.Error(w, "Open the OwnLink desktop app.", http.StatusForbidden)
			return
		}
		if r.Method != http.MethodGet && r.Method != http.MethodHead {
			if r.Header.Get("Origin") != "http://"+host || r.Header.Get("X-OwnLink-Desktop") != "1" {
				http.Error(w, "Open the OwnLink desktop app.", http.StatusForbidden)
				return
			}
		}
		if strings.HasPrefix(r.URL.Path, "/local/") && r.URL.Path != "/local/login" {
			cookie, err := r.Cookie("ownlink_desktop")
			if err != nil || subtle.ConstantTimeCompare([]byte(cookie.Value), []byte(a.desktopKey)) != 1 {
				http.Error(w, "Open the OwnLink desktop app.", http.StatusUnauthorized)
				return
			}
		}
		mux.ServeHTTP(w, r)
	})
}

func (a *app) desktopLogin(w http.ResponseWriter, r *http.Request) {
	var login struct{ Key string }
	if err := readJSON(w, r, 512, &login); err != nil ||
		subtle.ConstantTimeCompare([]byte(login.Key), []byte(a.desktopKey)) != 1 {
		http.Error(w, "Open the OwnLink desktop app.", http.StatusUnauthorized)
		return
	}
	http.SetCookie(w, &http.Cookie{
		Name: "ownlink_desktop", Value: a.desktopKey, Path: "/local/", HttpOnly: true, SameSite: http.SameSiteStrictMode,
	})
	w.WriteHeader(http.StatusNoContent)
}

func (a *app) desktopStatus(w http.ResponseWriter, _ *http.Request) {
	a.phoneMu.Lock()
	notices := append([]notice{}, a.notices...)
	lastSeen := a.lastSeen
	route, name := a.lastRoute, a.phoneName
	a.phoneMu.Unlock()
	var seen any
	if !lastSeen.IsZero() {
		seen = lastSeen
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"phoneSeen": seen, "phoneRoute": route, "phoneName": name, "notices": notices, "bluetooth": a.telephony.status(),
		"replies": a.replies.recent(),
	})
}

func cleanDial(number string) string {
	return strings.Map(func(r rune) rune {
		switch r {
		case ' ', '-', '(', ')', '.', '\t':
			return -1
		default:
			return r
		}
	}, number)
}
