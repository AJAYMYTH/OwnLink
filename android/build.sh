#!/usr/bin/env bash
set -euo pipefail
umask 077

android_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
project_dir=$(dirname -- "$android_dir")
sdk_dir=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}
key_store="${OWNLINK_ANDROID_KEYSTORE:-$android_dir/.build/ownlink-debug.p12}"
signer="$sdk_dir/build-tools/35.0.0/apksigner"

if [[ -n ${JAVA_HOME:-} ]]; then
  export PATH="$JAVA_HOME/bin:$PATH"
fi
if [[ -z "$sdk_dir" || ! -f "$sdk_dir/platforms/android-35/android.jar" || ! -x "$signer" ]]; then
  echo "Set ANDROID_HOME to an SDK with Android platform 35 and build tools 35.0.0." >&2
  exit 1
fi
if ! command -v javac >/dev/null || ! command -v keytool >/dev/null; then
  echo "Set JAVA_HOME to a JDK supported by Gradle 8.11.1, such as JDK 17 or 21." >&2
  exit 1
fi
mkdir -p -- "$android_dir/.build" "$project_dir/dist"
if [[ -n ${OWNLINK_ANDROID_KEYSTORE:-} ]]; then
  : "${OWNLINK_ANDROID_STORE_PASSWORD:?Set the release keystore password.}"
  : "${OWNLINK_ANDROID_KEY_ALIAS:?Set the release key alias.}"
  : "${OWNLINK_ANDROID_KEY_PASSWORD:?Set the release key password.}"
  if [[ ! -r "$key_store" ]]; then
    echo "The release keystore is missing or unreadable." >&2
    exit 1
  fi
else (
  flock 9
  if [[ ! -f "$key_store" ]]; then
    tmp=$(mktemp -d "$android_dir/.build/key.XXXXXX")
    trap 'rm -rf -- "$tmp"' EXIT
    keytool -genkeypair -keystore "$tmp/ownlink.p12" -storetype PKCS12 \
      -storepass android -keypass android -alias ownlink-debug -keyalg RSA -keysize 2048 \
      -validity 10000 -dname 'CN=OwnLink Development'
    mv -- "$tmp/ownlink.p12" "$key_store"
  fi
) 9>"$android_dir/.build/keystore.lock"
fi

"${GRADLE:-$android_dir/gradlew}" --project-dir "$android_dir" --no-daemon assembleRelease "$@"
apk="$android_dir/build/outputs/apk/release/OwnLink-release.apk"
"$signer" verify "$apk"
if [[ -n ${OWNLINK_ANDROID_CERT_SHA256:-} ]]; then
  fingerprint=$("$signer" verify --print-certs "$apk" | awk '/^Signer #1 certificate SHA-256 digest:/ { print $NF }')
  if [[ "$fingerprint" != "$OWNLINK_ANDROID_CERT_SHA256" ]]; then
    echo "The release APK signer does not match the expected certificate." >&2
    exit 1
  fi
fi
install -m644 "$apk" "$project_dir/dist/OwnLink.apk"
echo "$project_dir/dist/OwnLink.apk"
