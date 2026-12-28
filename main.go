package main

import (
	"context"
	"crypto/rand"
	"crypto/subtle"
	"crypto/tls"
	"encoding/hex"
	"errors"
	"flag"
	"fmt"
	"log"
	"net"
	"net/http"
	"os"
	"os/signal"
	"path/filepath"
	"strings"
	"sync"
	"syscall"
	"time"

	"github.com/godbus/dbus/v5"
)

type app struct {
	key         string
	desktopKey  string
	name        string
	inbox       fileShelf
	outbox      fileShelf
	phoneMu     sync.Mutex
	lastSeen    time.Time
	lastRoute   string
	phoneName   string
	notices     []notice
	directory   directoryStore
	alerts      chan desktopAlert
	telephony   *telephony
	lan         *lanGateway
	replies     *replyQueue
	openDesktop func(string, ...string)
}

func randomID(size int) (string, error) {
	b := make([]byte, size)
	_, err := rand.Read(b)
	return hex.EncodeToString(b), err
}

func loadKey(path string) (string, error) {
	b, err := os.ReadFile(path)
	if errors.Is(err, os.ErrNotExist) {
		key, err := randomID(32)
		if err != nil {
			return "", err
		}
		temp, err := os.CreateTemp(filepath.Dir(path), ".pairing-")
		if err != nil {
			return "", err
		}
		defer os.Remove(temp.Name())
		_, writeErr := fmt.Fprintln(temp, key)
		if err := errors.Join(writeErr, temp.Sync(), temp.Close()); err != nil {
			return "", err
		}
		return key, os.Rename(temp.Name(), path)
	}
	if err != nil {
		return "", err
	}
	key := strings.TrimSpace(string(b))
	if raw, err := hex.DecodeString(key); err != nil || len(raw) != 32 {
		return "", errors.New("invalid pairing key in state directory")
	}
	return key, nil
}

func main() {
	stateHome := os.Getenv("XDG_STATE_HOME")
	if stateHome == "" {
		home, err := os.UserHomeDir()
		if err != nil {
			log.Fatal(err)
		}
		stateHome = filepath.Join(home, ".local", "state")
	}
	state := flag.String("state", filepath.Join(stateHome, "ownlink"), "private state directory")
	ui := flag.Int("ui-port", 47655, "native desktop control port on 127.0.0.1")
	api := flag.Int("api-port", 47654, "phone API port on 127.0.0.1")
	lan := flag.Int("lan-port", 47656, "nearby phone HTTPS port, or -1 to disable")
	bt := flag.String("phone-bt", "", "Bluetooth address of the phone when multiple phones are connected")
	flag.Parse()

	if err := run(*state, *ui, *api, *lan, *bt); err != nil {
		log.Fatal(err)
	}
}

func run(state string, uiPort, apiPort, lanPort int, bt string) error {
	if err := os.MkdirAll(state, 0700); err != nil {
		return err
	}
	lock, err := os.OpenFile(filepath.Join(state, ".lock"), os.O_CREATE|os.O_RDWR, 0600)
	if err != nil {
		return err
	}
	defer lock.Close()
	if err := syscall.Flock(int(lock.Fd()), syscall.LOCK_EX|syscall.LOCK_NB); err != nil {
		return fmt.Errorf("lock OwnLink state directory: %w", err)
	}
	key, err := loadKey(filepath.Join(state, "pairing-key"))
	if err != nil {
		return err
	}
	desktopKey, err := loadKey(filepath.Join(state, "dashboard-key"))
	if err != nil {
		return err
	}
	inbox, err := newFileShelf(filepath.Join(state, "inbox"))
	if err != nil {
		return err
	}
	outbox, err := newFileShelf(filepath.Join(state, "outbox"))
	if err != nil {
		return err
	}
	replies, err := newReplyQueue(filepath.Join(state, "notification-replies.json"))
	if err != nil {
		return err
	}
	uiListener, err := net.Listen("tcp4", fmt.Sprintf("127.0.0.1:%d", uiPort))
	if err != nil {
		return err
	}
	defer uiListener.Close()
	apiListener, err := net.Listen("tcp4", fmt.Sprintf("127.0.0.1:%d", apiPort))
	if err != nil {
		return err
	}
	defer apiListener.Close()

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	bus, busErr := dbus.ConnectSessionBus()
	if busErr != nil {
		log.Printf("Desktop D-Bus unavailable: %v", busErr)
	} else {
		defer bus.Close()
	}
	name, _ := os.Hostname()
	if name == "" {
		name = "Fedora"
	}
	link := &app{key: key, desktopKey: desktopKey, name: name, inbox: inbox, outbox: outbox, replies: replies, alerts: make(chan desktopAlert, 32)}
	link.directory.path = filepath.Join(state, "phone-directory.json")
	if err := link.directory.load(); err != nil {
		log.Printf("Could not load the phone directory (%T)", err)
	}
	link.openDesktop = openDesktopWindow
	go replies.expirePeriodically(ctx)
	link.telephony = &telephony{bus: bus, address: bt, alert: link.queueAlert}
	if bus != nil {
		go link.showAlerts(ctx, bus)
		go link.telephony.monitor(ctx)
	}

	uiAddr, apiAddr := uiListener.Addr().String(), apiListener.Addr().String()
	ui := newServer(link.desktopHandler(uiAddr))
	api := newServer(link.phoneHandler())
	servers := []*http.Server{ui, api}
	results := make(chan error, 3)
	if lanPort >= 0 {
		certificate, pin, err := gatewayCertificate(state)
		if err != nil {
			return err
		}
		listener, err := net.Listen("tcp4", fmt.Sprintf("0.0.0.0:%d", lanPort))
		if err != nil {
			return err
		}
		defer listener.Close()
		link.lan = &lanGateway{port: listener.Addr().(*net.TCPAddr).Port, pin: pin, name: name}
		gateway := newServer(link.lanHandler())
		gateway.TLSConfig = &tls.Config{Certificates: []tls.Certificate{certificate}, MinVersion: tls.VersionTLS12}
		servers = append(servers, gateway)
		go func() { results <- gateway.ServeTLS(listener, "", "") }()
		go link.lan.advertise(ctx)
		log.Printf("OwnLink nearby HTTPS port: %d", link.lan.port)
	}
	go func() { results <- ui.Serve(uiListener) }()
	go func() { results <- api.Serve(apiListener) }()
	log.Printf("OwnLink native control ready on %s; remote API ready on %s", uiAddr, apiAddr)
	select {
	case <-ctx.Done():
	case err = <-results:
	}
	shutdown, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	for _, server := range servers {
		if server.Shutdown(shutdown) != nil {
			_ = server.Close()
		}
	}
	return err
}

func newServer(handler http.Handler) *http.Server {
	return &http.Server{
		Handler: handler, ReadHeaderTimeout: 5 * time.Second, IdleTimeout: 45 * time.Second,
		ReadTimeout: 20 * time.Minute, WriteTimeout: 20 * time.Minute, MaxHeaderBytes: 16 << 10,
	}
}

func (a *app) phoneHandler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /v1/status", func(w http.ResponseWriter, _ *http.Request) {
		writeJSON(w, http.StatusOK, map[string]any{
			"version": 1, "name": a.name, "bluetooth": a.telephony.status().Link, "notificationReplies": 1,
			"directoryImported": a.directory.snapshot().Imported,
		})
	})
	mux.HandleFunc("POST /v1/notifications", a.receiveNotice)
	mux.HandleFunc("GET /v1/replies/next", a.nextNotificationReply)
	mux.HandleFunc("POST /v1/replies/{id}/result", a.notificationReplyResult)
	mux.HandleFunc("POST /v1/directory", a.receiveDirectory)
	mux.HandleFunc("POST /v1/inbox", func(w http.ResponseWriter, r *http.Request) {
		storeFile(w, r, &a.inbox)
	})
	mux.HandleFunc("GET /v1/outbox", a.outbox.listHTTP)
	mux.HandleFunc("GET /v1/outbox/{id}", a.outbox.download)
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		secureHeaders(w)
		token, ok := strings.CutPrefix(r.Header.Get("Authorization"), "Bearer ")
		if !ok || subtle.ConstantTimeCompare([]byte(token), []byte(a.key)) != 1 {
			w.Header().Set("WWW-Authenticate", "Bearer")
			http.Error(w, "Check your OwnLink pairing key.", http.StatusUnauthorized)
			return
		}
		a.phoneMu.Lock()
		a.lastSeen = time.Now()
		a.lastRoute = "internet"
		if r.TLS != nil {
			a.lastRoute = "nearby"
		}
		if model := strings.TrimSpace(r.Header.Get("X-OwnLink-Device")); model != "" && len(model) <= 128 {
			a.phoneName = model
		}
		a.phoneMu.Unlock()
		mux.ServeHTTP(w, r)
	})
}
