package main

import (
	"context"
	"html"
	"os"
	"os/exec"
	"path/filepath"
	"time"

	"github.com/godbus/dbus/v5"
)

const notificationService = "org.freedesktop.Notifications"
const notificationPath = "/org/freedesktop/Notifications"

type desktopAlert struct {
	title, body, icon    string
	call                 phoneCall
	replyKey, replyToken string
}

type interactiveNotice struct {
	alert      desktopAlert
	owner      string
	activation string
	recorded   time.Time
}

func openDesktopWindow(activation string, args ...string) {
	service, err := os.Executable()
	if err != nil {
		return
	}
	program := filepath.Join(filepath.Dir(service), "ownlink-desktop")
	cmd := exec.Command(program, args...)
	if activation != "" {
		cmd.Env = append(os.Environ(), "XDG_ACTIVATION_TOKEN="+activation, "DESKTOP_STARTUP_ID="+activation)
	}
	// The GTK instance can live longer than the backend notification.
	if err := cmd.Start(); err == nil {
		go cmd.Wait()
	}
}

func (a *app) queueAlert(alert desktopAlert) {
	select {
	case a.alerts <- alert:
	default:
	}
}

func (a *app) showAlerts(ctx context.Context, bus *dbus.Conn) {
	signals := make(chan *dbus.Signal, 16)
	bus.Signal(signals)
	defer bus.RemoveSignal(signals)
	_ = bus.AddMatchSignalContext(ctx, dbus.WithMatchSender(notificationService),
		dbus.WithMatchInterface(notificationService), dbus.WithMatchObjectPath(notificationPath))

	object := bus.Object(notificationService, notificationPath)
	notices := make(map[uint32]interactiveNotice)
	ticker := time.NewTicker(1500 * time.Millisecond)
	defer ticker.Stop()
	closeNotice := func(id uint32, owner string) {
		deadline, cancel := context.WithTimeout(ctx, time.Second)
		defer cancel()
		_ = bus.Object(owner, notificationPath).CallWithContext(deadline, notificationService+".CloseNotification", 0, id).Err
	}
	for {
		select {
		case <-ctx.Done():
			return
		case alert := <-a.alerts:
			deadline, cancel := context.WithTimeout(ctx, 2*time.Second)
			hints := map[string]dbus.Variant{"desktop-entry": dbus.MakeVariant("ownlink")}
			var actions []string
			expires := int32(-1)
			if alert.replyToken != "" {
				actions = []string{"reply", "Reply"}
			}
			if alert.call.Ring != 0 {
				if a.openDesktop != nil {
					a.openDesktop("", "--live-call")
				}
				hints["urgency"] = dbus.MakeVariant(byte(2))
				hints["category"] = dbus.MakeVariant("call.incoming")
				actions = []string{"decline", "Decline"}
				if alert.call.State == "incoming" {
					actions = []string{"answer", "Answer", "decline", "Decline"}
				}
				actions = append(actions, "view", "View call")
				expires = 0
			}
			var id uint32
			if err := object.CallWithContext(deadline, notificationService+".Notify", 0, "OwnLink", uint32(0),
				alert.icon, alert.title, html.EscapeString(alert.body), actions, hints, expires).Store(&id); err == nil && len(actions) != 0 {
				var owner string
				if err := bus.BusObject().CallWithContext(deadline, "org.freedesktop.DBus.GetNameOwner", 0, notificationService).
					Store(&owner); err == nil {
					notices[id] = interactiveNotice{alert: alert, owner: owner, recorded: time.Now()}
				}
			}
			cancel()
		case signal, open := <-signals:
			if !open {
				return
			}
			if len(signal.Body) != 2 {
				continue
			}
			id, ok := signal.Body[0].(uint32)
			notice, known := notices[id]
			if !ok || !known || signal.Sender != notice.owner {
				continue
			}
			switch signal.Name {
			case notificationService + ".NotificationClosed":
				delete(notices, id)
			case notificationService + ".ActivationToken":
				notice.activation, _ = signal.Body[1].(string)
				notices[id] = notice
			case notificationService + ".ActionInvoked":
				action, _ := signal.Body[1].(string)
				alert := notice.alert
				if action == "reply" && alert.replyToken != "" {
					delete(notices, id)
					if a.openDesktop != nil {
						a.openDesktop(notice.activation, "--reply-key="+alert.replyKey, "--reply-token="+alert.replyToken)
					}
					closeNotice(id, notice.owner)
					continue
				}
				if action == "view" && alert.call.Ring != 0 {
					if a.openDesktop != nil {
						a.openDesktop(notice.activation, "--live-call")
					}
					continue
				}
				if alert.call.Ring == 0 || (action != "decline" && (action != "answer" || alert.call.State != "incoming")) {
					continue
				}
				delete(notices, id)
				closeNotice(id, notice.owner)
				go func(command callCommand) {
					if failure := a.telephony.perform(ctx, command); failure != nil {
						a.alert("Call action unavailable", failure.message, "call-start")
					} else if command.Action == "answer" {
						a.alert("Call answered", "Your Redmi is connected over Bluetooth.", "call-start")
					}
				}(callCommand{Action: action, ID: alert.call.ID, Ring: alert.call.Ring})
			}
		case <-ticker.C:
			now := a.telephony.status()
			for id, notice := range notices {
				alert := notice.alert
				if alert.call.Ring == 0 {
					if time.Since(notice.recorded) > 30*time.Minute {
						delete(notices, id)
					}
					continue
				}
				current, err := findCall(now, alert.call.ID)
				if err != nil || current.Ring != alert.call.Ring {
					delete(notices, id)
					closeNotice(id, notice.owner)
				}
			}
		}
	}
}
