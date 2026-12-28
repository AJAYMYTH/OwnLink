package main

import (
	"context"
	"errors"
	"net/http"
	"regexp"
	"sort"
	"strings"
	"sync"
	"time"

	"github.com/godbus/dbus/v5"
)

const (
	telephonyService   = "org.pipewire.Telephony"
	telephonyRoot      = "/org/pipewire/Telephony"
	gatewayInterface   = telephonyService + ".AudioGateway1"
	transportInterface = telephonyService + ".AudioGatewayTransport1"
	callInterface      = telephonyService + ".Call1"
	getObjects         = "org.freedesktop.DBus.ObjectManager.GetManagedObjects"
)

type managedObjects map[dbus.ObjectPath]map[string]map[string]dbus.Variant

type phoneCall struct {
	ID          dbus.ObjectPath `json:"id"`
	State       string          `json:"state"`
	Name        string          `json:"name"`
	Number      string          `json:"number"`
	Ring        uint64          `json:"ring,omitempty"`
	ConnectedAt int64           `json:"connectedAt,omitempty"`
}

type callState struct {
	gateway dbus.ObjectPath
	owner   string
	Link    string      `json:"link"`
	Audio   string      `json:"audio"`
	Calls   []phoneCall `json:"calls"`
}

type telephony struct {
	bus     *dbus.Conn
	address string
	alert   func(desktopAlert)
	mu      sync.RWMutex
	action  sync.Mutex
	current callState
}

func (t *telephony) status() callState {
	t.mu.RLock()
	defer t.mu.RUnlock()
	if t.current.Link == "" {
		return callState{Link: "unavailable", Calls: []phoneCall{}}
	}
	return t.current
}

func stringProp(props map[string]dbus.Variant, name string) string {
	value, _ := props[name].Value().(string)
	return value
}

func selectGateway(objects managedObjects, address string) (dbus.ObjectPath, string) {
	var gateway dbus.ObjectPath
	for path, interfaces := range objects {
		props, ok := interfaces[gatewayInterface]
		if !ok || (address != "" && !strings.EqualFold(address, stringProp(props, "Address"))) {
			continue
		}
		if gateway != "" {
			return "", "multiple"
		}
		gateway = path
	}
	if gateway == "" {
		return "", "disconnected"
	}
	return gateway, "connected"
}

func decodeCalls(objects managedObjects) []phoneCall {
	calls := make([]phoneCall, 0, len(objects))
	for path, interfaces := range objects {
		props := interfaces[callInterface]
		state := stringProp(props, "State")
		if state != "" && state != "disconnected" {
			calls = append(calls, phoneCall{
				ID: path, State: state, Name: stringProp(props, "Name"), Number: stringProp(props, "LineIdentification"),
			})
		}
	}
	sort.Slice(calls, func(i, j int) bool { return calls[i].ID < calls[j].ID })
	return calls
}

func (t *telephony) query(ctx context.Context) callState {
	result := callState{Link: "unavailable", Calls: []phoneCall{}}
	if t.bus == nil {
		return result
	}
	ctx, cancel := context.WithTimeout(ctx, 2*time.Second)
	defer cancel()
	if err := t.bus.BusObject().CallWithContext(ctx, "org.freedesktop.DBus.GetNameOwner", 0, telephonyService).
		Store(&result.owner); err != nil {
		return result
	}
	var gateways managedObjects
	if err := t.bus.Object(result.owner, telephonyRoot).CallWithContext(ctx, getObjects, 0).
		Store(&gateways); err != nil {
		return result
	}
	result.gateway, result.Link = selectGateway(gateways, t.address)
	if result.gateway == "" {
		return result
	}
	result.Audio = stringProp(gateways[result.gateway][transportInterface], "State")
	var calls managedObjects
	if err := t.bus.Object(result.owner, result.gateway).CallWithContext(ctx, getObjects, 0).Store(&calls); err != nil {
		result.Link = "unavailable"
		return result
	}
	result.Calls = decodeCalls(calls)
	return result
}

func (t *telephony) monitor(ctx context.Context) {
	ticker := time.NewTicker(1200 * time.Millisecond)
	defer ticker.Stop()
	var sequence uint64
	for {
		current := t.query(ctx)
		previous := t.status()
		var incoming []desktopAlert
		for i := range current.Calls {
			call := &current.Calls[i]
			if (call.State == "active" || call.State == "held") && previous.owner == current.owner && previous.gateway == current.gateway {
				if last, err := findCall(previous, call.ID); err == nil {
					call.ConnectedAt = last.ConnectedAt
				}
			}
			if call.State == "active" && call.ConnectedAt == 0 {
				call.ConnectedAt = time.Now().UnixMilli()
			}
			if call.State != "incoming" && call.State != "waiting" {
				continue
			}
			if previous.owner == current.owner && previous.gateway == current.gateway {
				if last, err := findCall(previous, call.ID); err == nil && last.State == call.State {
					call.Ring = last.Ring
				}
			}
			if call.Ring != 0 {
				continue
			}
			sequence++
			call.Ring = sequence
			incoming = append(incoming, desktopAlert{
				title: "Incoming phone call", body: callerName(*call), icon: "call-start",
				call: *call,
			})
		}
		t.mu.Lock()
		t.current = current
		t.mu.Unlock()
		for _, alert := range incoming {
			t.alert(alert)
		}
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
		}
	}
}

func callerName(call phoneCall) string {
	if call.Name != "" {
		return call.Name
	}
	if call.Number != "" && call.Number != "withheld" {
		return call.Number
	}
	return "Unknown caller"
}

var dialNumber = regexp.MustCompile(`^\+?[0-9]{1,32}$`)

type callCommand struct {
	Action string
	ID     dbus.ObjectPath
	Number string
	Ring   uint64
}

type callError struct {
	status  int
	message string
}

func (t *telephony) actionHTTP(w http.ResponseWriter, r *http.Request) {
	var command callCommand
	if err := readJSON(w, r, 2048, &command); err != nil {
		http.Error(w, "Invalid call action.", http.StatusBadRequest)
		return
	}
	if failure := t.perform(r.Context(), command); failure != nil {
		http.Error(w, failure.message, failure.status)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (t *telephony) perform(ctx context.Context, command callCommand) *callError {
	if !t.action.TryLock() {
		return &callError{http.StatusConflict, "Another call action is in progress."}
	}
	defer t.action.Unlock()
	current := t.query(ctx)
	if current.Link != "connected" {
		return &callError{http.StatusConflict, "Connect your Redmi over Bluetooth first."}
	}
	path := current.gateway
	var method string
	var args []any
	switch command.Action {
	case "dial":
		number := cleanDial(command.Number)
		if !dialNumber.MatchString(number) {
			return &callError{http.StatusBadRequest, "Enter a phone number with digits and an optional leading +."}
		}
		if len(current.Calls) > 0 {
			return &callError{http.StatusConflict, "End the current call before dialing."}
		}
		method, args = gatewayInterface+".Dial", []any{number}
	case "answer", "decline", "hangup", "audio":
		call, err := findCall(current, command.ID)
		if err != nil {
			return &callError{http.StatusConflict, err.Error()}
		}
		if command.Ring != 0 {
			known := t.status()
			ringing, err := findCall(known, command.ID)
			if known.owner != current.owner || known.gateway != current.gateway || err != nil ||
				ringing.Ring != command.Ring || ringing.State != call.State {
				return &callError{http.StatusConflict, "This call is no longer ringing."}
			}
		}
		switch command.Action {
		case "answer":
			if call.State != "incoming" {
				return &callError{http.StatusConflict, "This call is no longer ringing."}
			}
			path, method = call.ID, callInterface+".Answer"
		case "decline":
			if call.State != "incoming" && call.State != "waiting" {
				return &callError{http.StatusConflict, "This call is no longer ringing."}
			}
			path, method = call.ID, callInterface+".Hangup"
		case "hangup":
			path, method = call.ID, callInterface+".Hangup"
		case "audio":
			if call.State != "active" || current.Audio == "" || current.Audio == "active" {
				return &callError{http.StatusConflict, "Bluetooth audio is already active or is unavailable for this call."}
			}
			method = transportInterface + ".Activate"
		}
	default:
		return &callError{http.StatusBadRequest, "Unknown call action."}
	}
	deadline, cancel := context.WithTimeout(ctx, 12*time.Second)
	defer cancel()
	if err := t.bus.Object(current.owner, path).CallWithContext(deadline, method, 0, args...).Err; err != nil {
		return &callError{http.StatusConflict, "The phone could not complete that action. Check the current call on your Redmi."}
	}
	return nil
}

func findCall(s callState, id dbus.ObjectPath) (phoneCall, error) {
	for _, call := range s.Calls {
		if call.ID == id {
			return call, nil
		}
	}
	return phoneCall{}, errors.New("This call has already ended.")
}
