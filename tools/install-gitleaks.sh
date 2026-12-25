#!/usr/bin/env bash
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

#
# Installs the gitleaks release the repository pins, into tools/.tools/bin, after verifying the
# upstream SHA-256. CI runs this before tools/gitleaks-scan.mjs so the scan is a real gate even on
# images that do not carry the binary (the Gitee Go Maven image is one).
#
# The version and checksums file are the release's, not a floating "latest": a scanner that moves
# underneath the allowlist is not a reproducible gate. Set GITLEAKS_VERSION to test an upgrade, and
# GITLEAKS_DOWNLOAD_BASE to point at a mirror that serves the same release assets.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
version="${GITLEAKS_VERSION:-8.30.1}"
dest="$root/tools/.tools/bin"
binary="$dest/gitleaks"

if [ -x "$binary" ] && [ "$("$binary" version)" = "$version" ]; then
  echo "gitleaks $version already installed at $binary"
  exit 0
fi

case "$(uname -s)" in
  Linux) os=linux ;;
  Darwin) os=darwin ;;
  *) echo "unsupported operating system: $(uname -s)" >&2; exit 2 ;;
esac
case "$(uname -m)" in
  x86_64 | amd64) arch=x64 ;;
  arm64 | aarch64) arch=arm64 ;;
  *) echo "unsupported architecture: $(uname -m)" >&2; exit 2 ;;
esac

archive="gitleaks_${version}_${os}_${arch}.tar.gz"
release="https://github.com/gitleaks/gitleaks/releases/download/v${version}"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

# GitHub first, then two read-only proxies for networks where github.com is unreachable. The SHA-256
# check below is what makes a mirror safe to use: it can serve bytes, but it cannot change them.
bases=()
if [ -n "${GITLEAKS_DOWNLOAD_BASE:-}" ]; then
  bases+=("$GITLEAKS_DOWNLOAD_BASE")
else
  bases+=("$release" "https://ghfast.top/$release" "https://ghproxy.net/$release")
fi

downloaded=0
for base in "${bases[@]}"; do
  echo "downloading gitleaks $version ($os/$arch) from $base"
  if curl -fsSL --connect-timeout 10 --max-time 120 --retry 2 --retry-delay 1 \
      "$base/$archive" -o "$tmp/$archive" \
    && curl -fsSL --connect-timeout 10 --max-time 60 --retry 2 --retry-delay 1 \
      "$base/gitleaks_${version}_checksums.txt" -o "$tmp/checksums.txt"; then
    downloaded=1
    break
  fi
done
if [ "$downloaded" != 1 ]; then
  echo "could not download gitleaks $version; set GITLEAKS_DOWNLOAD_BASE to a mirror" >&2
  exit 1
fi

expected="$(awk -v name="$archive" '$2 == name { print $1 }' "$tmp/checksums.txt")"
if [ -z "$expected" ]; then
  echo "no checksum for $archive in gitleaks_${version}_checksums.txt" >&2
  exit 1
fi
if command -v sha256sum >/dev/null 2>&1; then
  actual="$(sha256sum "$tmp/$archive" | awk '{ print $1 }')"
else
  actual="$(shasum -a 256 "$tmp/$archive" | awk '{ print $1 }')"
fi
if [ "$actual" != "$expected" ]; then
  echo "checksum mismatch for $archive: expected $expected, got $actual" >&2
  exit 1
fi

mkdir -p "$dest"
tar -xzf "$tmp/$archive" -C "$tmp" gitleaks
install -m 0755 "$tmp/gitleaks" "$binary"
echo "installed gitleaks $version at $binary"
