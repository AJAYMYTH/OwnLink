#!/usr/bin/env bash
set -euo pipefail

version=${1:?Usage: scripts/build-fedora.sh VERSION [amd64|arm64]}
arch=${2:-$(go env GOARCH)}
if [[ ! "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
  echo "Expected a version like 0.5.2." >&2
  exit 1
fi
case "$arch" in
  amd64) fedora_arch=x86_64 ;;
  arm64) fedora_arch=aarch64 ;;
  *) echo "Supported architectures are amd64 and arm64." >&2; exit 1 ;;
esac

cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.."
stage=$(mktemp -d)
trap 'rm -rf -- "$stage"' EXIT
name="OwnLink-$version-fedora-$fedora_arch"
bundle="$stage/$name"
mkdir -p -- "$bundle" dist
CGO_ENABLED=0 GOOS=linux GOARCH="$arch" go build -trimpath -buildvcs=false -ldflags='-s -w' -o "$bundle/ownlink" .
python3 desktop/build.py "$bundle"
install -m644 LICENSE README.md THIRD_PARTY_NOTICES.txt "$bundle/"
tar --sort=name --owner=0 --group=0 --numeric-owner -C "$stage" -czf "$stage/$name.tar.gz" "$name"
install -m644 "$stage/$name.tar.gz" "dist/$name.tar.gz"
printf '%s\n' "dist/$name.tar.gz"
