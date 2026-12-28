# Contributing to OwnLink

Start with the [build instructions](README.md#build-from-source). Use synthetic contacts, call details, notifications, and files when reporting issues or writing tests.

## Before opening a pull request

- Run `gofmt` on changed Go files and run `go vet ./...`.
- Run the Go tests with the race detector and the private D-Bus session below.
- Run `./android/build.sh` for Android changes and `python3 desktop/build.py` for desktop changes. Describe any testing on physical devices in the pull request.

```sh
dbus-run-session -- sh -c 'OWNLINK_TEST_DBUS="$DBUS_SESSION_BUS_ADDRESS" go test -race ./...'
```

## Cutting a release

Update `versionName` and increment `versionCode` in [android/build.gradle](android/build.gradle). Add a matching `## vX.Y.Z` section to [CHANGELOG.md](CHANGELOG.md). Once CI passes on the release commit, tag it `vX.Y.Z` and push the tag. The release workflow verifies the tag, tests the source, builds Fedora RPMs and archives for both architectures, and signs the APK. It publishes the files and checksums together.

GitHub Actions uses the encrypted repository secrets `OWNLINK_ANDROID_KEYSTORE_BASE64`, `OWNLINK_ANDROID_STORE_PASSWORD`, `OWNLINK_ANDROID_KEY_ALIAS`, and `OWNLINK_ANDROID_KEY_PASSWORD`. The repository variable `OWNLINK_ANDROID_CERT_SHA256` records the expected public signing certificate digest. Keep a private backup of the signing key to preserve in-place Android updates.
