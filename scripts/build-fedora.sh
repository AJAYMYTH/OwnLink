#!/usr/bin/env bash
set -euo pipefail

version=${1:?Usage: scripts/build-fedora.sh VERSION [amd64|arm64] [--rpm]}
arch=${2:-$(go env GOARCH)}
format=${3:-}
if [[ -n "$format" && "$format" != --rpm ]] || (( $# > 3 )); then
  echo "Usage: scripts/build-fedora.sh VERSION [amd64|arm64] [--rpm]" >&2
  exit 1
fi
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

if [[ "$format" == --rpm ]]; then
  command -v desktop-file-install >/dev/null
  command -v desktop-file-validate >/dev/null
  install -m644 packaging/fedora/ownlink.desktop "$stage/"
  # CI installs build tools through apt, outside the RPM database.
  rpmbuild -bb --nodeps --target "$fedora_arch" \
    --define "_topdir $stage/rpmbuild" \
    --define "_sourcedir $stage" \
    --define "ownlink_version $version" \
    packaging/fedora/ownlink.spec
  rpm_file="ownlink-$version-1.$fedora_arch.rpm"
  install -m644 "$stage/rpmbuild/RPMS/$fedora_arch/$rpm_file" "dist/$rpm_file"
  printf '%s\n' "dist/$rpm_file"
fi
