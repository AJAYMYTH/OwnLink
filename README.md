# OwnLink

[![CI](https://github.com/AJAYMYTH/OwnLink/actions/workflows/ci.yml/badge.svg)](https://github.com/AJAYMYTH/OwnLink/actions/workflows/ci.yml)

OwnLink links a Fedora desktop with an Android phone. The native GTK 4 app shows phone notifications, shared files, contacts, recent calls, and Bluetooth call controls.

Use **Status → Check connection** on Fedora to see the phone’s latest network check-in. Bluetooth calling has its own status on the same page. The phone checks in while its OwnLink window is open. Both apps show brief animated messages for connection, transfers, and other actions.

Both apps follow the system’s light or dark theme and use the same rounded Material Symbols. Fedora’s GTK navigation dock refracts the content behind it. Android 13 and later can render live refraction on hardware-accelerated displays, with a solid Material surface on other devices. Screen transitions and press feedback respect the system animation setting.

[Build plan and NectarLink review](PLAN.md)

## Install

1. Download the Fedora RPM and signed APK from [GitHub Releases](https://github.com/AJAYMYTH/OwnLink/releases/latest). Use `uname -m` on Fedora to choose `x86_64` or `aarch64`.
2. Install the RPM with DNF. For v0.5.3, run `sudo dnf install ./ownlink-0.5.3-1."$(uname -m)".rpm` from the download folder.
3. Open **OwnLink** from Fedora’s app menu, or run `ownlink` in a terminal. The launcher starts the background service.
4. Open the signed APK on your Android phone, install it, and pair the devices.

The portable Fedora archives are also available. Install `gtk4` and `python3-gobject`, then extract the archive and run `./ownlink-desktop` from its folder. Bluetooth calls use PipeWire and WirePlumber.

If you previously installed a per-user launcher, rename `~/.local/share/applications/ownlink.desktop` so Fedora uses the RPM’s menu entry. Your pairing and files stay in your user state directory.

Each release includes `SHA256SUMS`. Run `sha256sum --check --ignore-missing SHA256SUMS` alongside the files you downloaded.

## Pair over Wi-Fi or a Redmi hotspot

1. Connect Fedora to your Redmi’s hotspot, or connect both devices to the same Wi-Fi.
2. Open **OwnLink** on Fedora and click **Pair phone**. The window shows a QR code and advertises the computer nearby for five minutes.
3. Open OwnLink on the phone. Tap the nearby computer when it appears, or tap **Scan QR**. Allow camera access and scan the code on Fedora. The QR code carries a single-use invitation and verifies the local HTTPS connection. If the phone cannot discover the computer, **Scan QR** can still connect using the address in the code.
4. If Fedora gets a different local network address, open **Pair phone** and scan its new QR code. If only discovery fails, use the QR directly. If the connection also fails, check that both devices can reach the same local network and that Fedora accepts TCP 47656. Nearby discovery uses UDP destination port 47657 on the phone.

## Permissions and tests

- Under **Alerts**, turn on **Mirror notifications to Fedora** and grant OwnLink **Notification access** when Android opens its settings. This starts background sync and shows a connection notification when phone alerts are allowed. **Allow OwnLink alerts** controls the alerts OwnLink posts on the phone. Manage both permissions in Android settings. [Android notification permission](https://developer.android.com/develop/ui/compose/notifications/notification-permission)
- Use **Send test alert to Fedora** to verify the network link. Check the **Alerts** tab on Fedora for the test, then trigger a fresh notification from a messaging app on the phone to check mirroring. A Bluetooth connection can handle calls before the phone and Fedora pair for network sync.
- On the Redmi, open **Calls → Import once**. OwnLink requests contacts and call history access once and imports whichever data Android grants. Fedora keeps that copy across restarts. Use **Import again** to replace it or **Clear saved copy** on Fedora to delete it. Manage denied or revoked permissions in Android’s app settings. Android can restrict call history access based on how the app was installed. [Android permissions](https://developer.android.com/reference/android/Manifest.permission#READ_CALL_LOG)
- **Make a call from this phone** requests Android’s phone permission and places a cellular call through the system. For Fedora’s controls and call audio, connect the Redmi in Bluetooth settings and enable **Phone calls** for the computer. To answer from Fedora, click **Answer** in the **Calls** tab or in the desktop notification if your desktop displays notification buttons. You can also decline from either place. Fedora uses PipeWire and WirePlumber for Bluetooth calls. [PipeWire Telephony API](https://github.com/PipeWire/pipewire/blob/master/spa/plugins/bluez5/README-Telephony.md)
- The **Live call** popup shows the caller, call state, and elapsed time once answered. It opens for incoming Bluetooth calls while the OwnLink service is running. Use **Transfer to Fedora** when the call is active and audio is elsewhere. To move audio back, select **Phone** in the Redmi’s in-call audio menu. **End call** hangs up. If the popup is dismissed, reopen it from **Calls → Open live call**.
- **Send file** on Fedora, then tap **Refresh files from Fedora** on Android. Tap a file and choose where to save it. On the phone use **Send file to Fedora** or pick **OwnLink** in the share sheet to test the reverse direction. Each file can be up to 512 MiB. Each direction holds up to 100 files or 4 GiB.

## Connect across different networks

The existing private Tailscale option remains available. Sign in to the same Tailscale network on both devices, and use `tailscale serve --bg 47654` on Fedora to publish the phone API privately. On both apps, open **Internet setup** and enter the HTTPS URL and pairing key on Android. Calls and their audio still require Bluetooth range. [Tailscale Serve](https://tailscale.com/docs/features/tailscale-serve)

## Build from source

The Fedora build requires Go 1.23 or newer and Python 3. Android uses the included Gradle 8.11.1 wrapper with JDK 17 or 21, SDK Platform 35, and Build Tools 35.0.0. Set `ANDROID_HOME` to the SDK path. The Android build creates a local development key in `android/.build`. Keep that key for updates to APKs you sign locally. Install GitHub release APKs over other official release APKs.

```sh
mkdir -p dist
CGO_ENABLED=0 go build -buildvcs=false -trimpath -ldflags='-s -w' -o dist/ownlink .
python3 desktop/build.py
./android/build.sh
go test -buildvcs=false ./...
```

To build Fedora release files locally, install `rpm-build` and `desktop-file-utils`, then run `scripts/build-fedora.sh 0.5.3 amd64 --rpm` or use `arm64` for ARM64. Both the RPM and the portable archive appear in `dist`.

Run the Bluetooth command contract test in a private D-Bus session.

```sh
dbus-run-session -- sh -c 'OWNLINK_TEST_DBUS="$DBUS_SESSION_BUS_ADDRESS" go test -buildvcs=false -v ./...'
```

## Reply to messages from Fedora

1. Pair the phone and Fedora over the network. Open **Alerts** on the Redmi and turn on **Reply from Fedora**. OwnLink will enable mirroring and guide you through Android Notification access if needed. The ongoing connection notification offers **Pause sync**.
2. When a message appears on Fedora, choose **Reply** from the desktop notification or from **Alerts** in OwnLink. Write the message in the editor and select **Send reply**. The button appears when Android offers a usable inline text reply and your desktop supports notification buttons. If the original notification changes, use the latest one.
3. Keep OwnLink running on Fedora. With the Redmi screen locked, try one reply on Wi-Fi, then repeat across a brief network drop. A pending reply waits up to 15 minutes. **Reply handed to the phone app** means OwnLink invoked the app's reply action. Check the conversation for the app's own send or delivery status.

On the Redmi, check **Settings → Apps → Manage apps → OwnLink** for **Background autostart** and battery saver options. If HyperOS suspends sync when the screen locks, enable autostart and choose **No restrictions** where available. If Android blocks Notification access as a restricted setting after you install the APK, use Android’s instructions for granting access to a trusted app. Use Tailscale on both devices to reply away from Fedora’s local network. [Xiaomi app settings](https://trust.mi.com/docs/miui-privacy-white-paper-global/3/1/) · [Android restricted settings](https://support.google.com/android/answer/12623953)

## Project information

See the [changelog](CHANGELOG.md), [contribution guide](CONTRIBUTING.md), and [security policy](SECURITY.md). OwnLink’s original code is available under the [MIT License](LICENSE). Bundled third-party material has its own [desktop notices](THIRD_PARTY_NOTICES.txt) and [Android notices](android/assets).
