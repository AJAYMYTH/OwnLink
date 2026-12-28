package main

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/godbus/dbus/v5"
)

func TestPipeWireCallAdapter(t *testing.T) {
	address := os.Getenv("OWNLINK_TEST_DBUS")
	if address == "" {
		t.Skip("run in an isolated D-Bus session with OWNLINK_TEST_DBUS set to its address")
	}
	mock, err := dbus.Connect(address)
	if err != nil {
		t.Fatal(err)
	}
	defer mock.Close()
	reply, err := mock.RequestName(telephonyService, dbus.NameFlagDoNotQueue)
	if err != nil || reply != dbus.RequestNameReplyPrimaryOwner {
		t.Fatalf("could not register mock PipeWire service: %v (%v)", err, reply)
	}
	client, err := dbus.Connect(address)
	if err != nil {
		t.Fatal(err)
	}
	defer client.Close()

	const gateway = dbus.ObjectPath(telephonyRoot + "/ag1")
	const call = dbus.ObjectPath(gateway + "/call1")
	const manager = "org.freedesktop.DBus.ObjectManager"
	gateways := managedObjects{
		gateway: {
			gatewayInterface:   {"Address": dbus.MakeVariant("00:00:00:00:00:01")},
			transportInterface: {"State": dbus.MakeVariant("idle")},
		},
		dbus.ObjectPath(telephonyRoot + "/ag2"): {
			gatewayInterface: {"Address": dbus.MakeVariant("00:00:00:00:00:02")},
		},
	}
	events := make(chan string, 4)
	var state atomic.Value
	state.Store("incoming")
	// Calls report a separate object tree under the active gateway.
	exports := []struct {
		path dbus.ObjectPath
		name string
		fns  map[string]interface{}
	}{
		{telephonyRoot, manager, map[string]interface{}{
			"GetManagedObjects": func() (managedObjects, *dbus.Error) { return gateways, nil },
		}},
		{gateway, manager, map[string]interface{}{
			"GetManagedObjects": func() (managedObjects, *dbus.Error) {
				if state.Load().(string) == "" {
					return managedObjects{}, nil
				}
				return managedObjects{
					call: {callInterface: {"State": dbus.MakeVariant(state.Load().(string)), "Name": dbus.MakeVariant("Test caller")}},
				}, nil
			},
		}},
		{gateway, gatewayInterface, map[string]interface{}{
			"Dial": func(number string) *dbus.Error { events <- number; return nil },
		}},
		{gateway, transportInterface, map[string]interface{}{
			"Activate": func() *dbus.Error { events <- "audio"; return nil },
		}},
		{call, callInterface, map[string]interface{}{
			"Answer": func() *dbus.Error { state.Store("active"); events <- "answer"; return nil },
			"Hangup": func() *dbus.Error { state.Store(""); events <- "hangup"; return nil },
		}},
	}
	for _, export := range exports {
		if err := mock.ExportMethodTable(export.fns, export.path, export.name); err != nil {
			t.Fatal(err)
		}
	}

	calls := &telephony{bus: client, address: "00:00:00:00:00:01"}
	current := calls.query(context.Background())
	if current.Link != "connected" || len(current.Calls) != 1 || current.Calls[0].State != "incoming" {
		t.Fatalf("could not read incoming call: %+v", current)
	}
	for _, action := range []string{"answer", "audio", "hangup", "dial"} {
		body := fmt.Sprintf(`{"action":%q,"id":%q,"number":"+1 (555) 0100"}`, action, call)
		r := httptest.NewRequest(http.MethodPost, "/local/calls", strings.NewReader(body))
		w := httptest.NewRecorder()
		calls.actionHTTP(w, r)
		checkStatus(t, w, 204)
		want := action
		if action == "dial" {
			want = "+15550100"
		}
		if got := <-events; got != want {
			t.Fatalf("unexpected D-Bus operation: %q, expected %q", got, want)
		}
	}

	// Exercise the notification button through a separate desktop service on the isolated bus.
	reply, err = mock.RequestName(notificationService, dbus.NameFlagDoNotQueue)
	if err != nil || reply != dbus.RequestNameReplyPrimaryOwner {
		t.Fatalf("could not register mock notification service: %v (%v)", err, reply)
	}
	buttons := make(chan []string, 1)
	err = mock.ExportMethodTable(map[string]any{
		"Notify": func(_ string, _ uint32, _ string, _ string, _ string, actions []string, _ map[string]dbus.Variant, _ int32) (uint32, *dbus.Error) {
			if len(actions) != 0 {
				buttons <- actions
			}
			return 51, nil
		},
		"CloseNotification": func(uint32) *dbus.Error { return nil },
	}, notificationPath, notificationService)
	if err != nil {
		t.Fatal(err)
	}
	link := testApp(t)
	link.telephony = calls
	windows := make(chan []string, 2)
	link.openDesktop = func(activation string, args ...string) {
		windows <- append([]string{activation}, args...)
	}
	calls.alert = link.queueAlert
	state.Store("incoming")
	ctx, stop := context.WithCancel(context.Background())
	defer stop()
	go link.showAlerts(ctx, client)
	go calls.monitor(ctx)
	select {
	case actions := <-buttons:
		if strings.Join(actions, ",") != "answer,Answer,decline,Decline,view,View call" {
			t.Fatalf("unexpected notification actions: %v", actions)
		}
	case <-time.After(4 * time.Second):
		t.Fatal("no incoming call notification")
	}
	select {
	case args := <-windows:
		if len(args) != 2 || args[1] != "--live-call" {
			t.Fatalf("incoming call did not request the live popup: %v", args)
		}
	case <-time.After(4 * time.Second):
		t.Fatal("no automatic live call popup")
	}
	if err := mock.Emit(notificationPath, notificationService+".ActionInvoked", uint32(51), "answer"); err != nil {
		t.Fatal(err)
	}
	select {
	case got := <-events:
		if got != "answer" {
			t.Fatalf("notification did not answer the call: %q", got)
		}
	case <-time.After(4 * time.Second):
		t.Fatal("notification action did not reach PipeWire")
	}
	token := strings.Repeat("a", 64)
	data := fmt.Sprintf(`{"key":"fixture-reply","title":"Test notification","app":"Test app","replyToken":%q,"replyClient":%q}`,
		token, strings.Repeat("b", 32))
	notification := httptest.NewRequest("POST", "/v1/notifications", strings.NewReader(data))
	w := httptest.NewRecorder()
	link.receiveNotice(w, notification)
	checkStatus(t, w, 204)
	select {
	case actions := <-buttons:
		if strings.Join(actions, ",") != "reply,Reply" {
			t.Fatalf("expected the actionable reply notification, got %v", actions)
		}
	case <-time.After(4 * time.Second):
		t.Fatal("no Reply button in the desktop notification")
	}
	if err := mock.Emit(notificationPath, notificationService+".ActivationToken", uint32(51), "desktop-fixture"); err != nil {
		t.Fatal(err)
	}
	if err := mock.Emit(notificationPath, notificationService+".ActionInvoked", uint32(51), "reply"); err != nil {
		t.Fatal(err)
	}
	select {
	case args := <-windows:
		if strings.Join(args, " ") != "desktop-fixture --reply-key=fixture-reply --reply-token="+token {
			t.Fatalf("Reply action launched the wrong composer: %v", args)
		}
	case <-time.After(4 * time.Second):
		t.Fatal("desktop notification did not open the reply composer")
	}
}
