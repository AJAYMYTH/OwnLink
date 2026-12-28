# OwnLink build plan

OwnLink connects one Redmi Note 14 to one Fedora desktop. The first release mirrors Android notifications, sends files in both directions, and lets the desktop dial and answer cellular calls while the phone is in Bluetooth range.

## NectarLink review

- The repository includes a Rust networking core, a Qt desktop client, and a Kotlin Android client. It pairs devices with QR or verified codes, uses authenticated QUIC, and supports Tailscale alongside its local transports. [Repository](https://github.com/thtbee/nectarlink)
- NectarLink's Android call protocol handles call state and commands on the phone. Its Linux guide directs call audio over Bluetooth. OwnLink can use Fedora's existing HFP telephony service for commands and audio, which also keeps telephony permissions out of the Android companion. [Call protocol](https://github.com/thtbee/nectarlink/blob/main/docs/protocol/calls.md) · [Linux call audio](https://nectarlink.org/docs/calls) · [PipeWire Telephony API](https://github.com/PipeWire/pipewire/blob/master/spa/plugins/bluez5/README-Telephony.md)

## Build order

1. Build a single Fedora executable in Go with an embedded dashboard. Serve the dashboard and the phone API on separate loopback ports. Publish only the phone API via private Tailscale Serve HTTPS, with a randomly generated pairing key for the phone.
2. Build a native Android companion using `NotificationListenerService`, Android's file picker and share sheet, and HTTPS. Keep notification content in memory and stream file bodies. Show connection and transfer errors on the device where the action started.
3. Use PipeWire's session D-Bus telephony service to read the connected phone and its calls, place calls, and answer or end them. Let WirePlumber route the HFP call streams to Fedora's microphone and speakers.
4. Test authenticated transfer in both directions, notification delivery and deduplication, and the call adapter against D-Bus response fixtures. Build the Fedora executable and Android APK, then check the dashboard and document the Redmi hardware checks.

The desktop layout puts a full-width connection strip over a two-column workspace. Notifications get the wider column. Calls and files remain visible together in the narrower column. A navy sidebar holds pairing. Cool gray `#eef2f6`, white `#ffffff`, ink `#18283d`, navy `#162a43`, blue `#2456a6`, and teal `#087f71` distinguish surfaces, actions, and live status. System fonts keep the embedded UI self-contained.

## Native desktop and nearby pairing

The next release uses a GTK 4 desktop window with four sections: Pair phone, Notifications, Calls, and Files. GTK’s system fonts and controls handle text and interaction. A blue primary action opens pairing. The QR card uses an ink-on-white code and the active network address. Calls keep the dial field above Bluetooth call controls, contacts, and recent calls.

Start the local gateway when the OwnLink service starts. Advertise the computer on the selected LAN while a pairing invitation is open. The Android app listens for nearby computers while its window is open. The QR code contains the address, a TLS certificate fingerprint and a single-use invitation. It works independently of discovery. Keep the existing private HTTPS endpoint for connecting across networks.

Offer Android permissions separately. The notification listener mirrors incoming alerts, and Android’s notification permission lets OwnLink post its own transfer alerts. Read contacts and call history only when the user chooses to share them with Fedora. Keep Bluetooth call control on Fedora and use Android’s regular call permission for the companion’s own dialer.

## Connection status and feedback

Keep the signed Android app on native Views. Material-style hierarchy gives Status, Alerts, Files and Calls their own places. Restrict the glass effect to the bottom navigation and temporary feedback. Use opaque content cards, navy for the connection summary, blue for primary actions, and teal for a live link.

Verify the network with authenticated foreground checks. Show its freshness separately from Bluetooth. Animate brief feedback on Android and Fedora and respect system animation settings. Let incoming Bluetooth calls be answered in the Calls view or straight from the Fedora notification. Keep the QR guide centered over an aspect-correct rear camera preview.

## Notification replies and weak connections

Advertise only Android notifications with a usable inline Reply action. Bind each queued reply to that notification revision and the phone that advertised it. Fedora persists pending replies for up to 15 minutes and clears the text when delivery ends. Android records each attempt before invoking the messaging app, so a dropped acknowledgement or app restart cannot send the same reply twice automatically.

The Android Alerts tab offers a user-controlled background messaging link. It uses one foreground service and a lightweight long-poll request, with backoff when the network is unavailable. Fedora displays queued, handed to app, or failed. The messaging app can provide its own delivery confirmation.

## Android visual update

Keep the four Android destinations and upgrade the controls to native Material 3 Views. Use rounded Material Symbols at consistent sizes, Material text fields, cards, switches, navigation, and dialogs. Keep the connection summary as the strongest surface. Let a small navigation dock refract the screen underneath on Android 13+ using a bounded GPU shader. Use a tonal surface on older devices. Animate selection, progress and feedback without moving controls or hiding their final state when system animations are disabled.

## Fedora visual update

Match the Android app’s order and visual vocabulary in native GTK. Use Status, Alerts, Files, and Calls in a floating navigation dock, the same rounded Material Symbols, and an opaque navy status card. Refract the live GTK content under the dock with bounded transforms and a light edge highlight. Keep live call, reply, and pairing windows in the same palette. Use short tab and feedback transitions that follow GTK’s animation setting.
