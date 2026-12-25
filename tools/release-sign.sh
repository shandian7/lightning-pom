#!/usr/bin/env bash
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

# Signs release packages with the Ed25519 release key (upgrade centre P2, §11), and writes the
# sha256 sidecar a remote channel needs.
#
# The executor verifies sha256 + Ed25519 before it unpacks (UpgradePackage.verify), so every tar.gz a
# channel serves needs a detached .sig beside it. The signature is the raw 64-byte Ed25519 value,
# base64-wrapped - the format UpgradePackage.verify already accepts - so signing and verifying share
# one definition of "a signature" instead of two tools that happen to agree today.
#
# Gitee's release API has no sha256 field (assets carry only name and browser_download_url), so a
# remote upgrade reads <package>.sha256 beside the package. This script writes it in sha256sum's
# "<hash>  <name>" form. The sidecar is not a signature: it catches transport damage and gives a
# human something to compare; Ed25519 remains the trust anchor.
#
#   tools/release-sign.sh <private-key> <package.tar.gz> [more packages...]
#
# Writes <package>.sig and <package>.sha256 beside each package, then verifies each freshly written
# signature against the public half of the key it just used. A signing step that cannot prove its own
# output would turn a key mistake (wrong file, wrong key, truncated .sig) into an upgrade that fails on
# a machine far away, days later.
set -euo pipefail

key="${1:-}"
shift || true
if [ -z "$key" ] || [ "$#" -eq 0 ]; then
  echo "usage: $0 <private-key> <package.tar.gz> [more packages...]" >&2
  exit 2
fi
if [ ! -f "$key" ]; then
  echo "[release-sign] no such key: $key" >&2
  exit 1
fi

work="$(mktemp -d "${TMPDIR:-/tmp}/lightningpom-release-sign.XXXXXX")"
trap 'rm -rf "$work"' EXIT
openssl pkey -in "$key" -pubout -out "$work/trust.pem"

status=0
for package in "$@"; do
  if [ ! -f "$package" ]; then
    echo "[release-sign] no such package: $package" >&2
    status=1
    continue
  fi
  sig="$package.sig"
  openssl pkeyutl -sign -inkey "$key" -rawin -in "$package" -out "$work/raw.sig"
  base64 < "$work/raw.sig" > "$sig"
  # Two checks, because a .sig that is one but not both is still an upgrade that dies far away:
  #   1. the raw signature verifies against this key's public half;
  #   2. the base64 file decodes back to exactly those bytes - the decoding Java does.
  if openssl pkeyutl -verify -pubin -inkey "$work/trust.pem" -rawin -in "$package" -sigfile "$work/raw.sig" \
      > "$work/verify.out" 2>&1 && base64 -d < "$sig" | cmp -s - "$work/raw.sig"; then
    echo "[release-sign] $sig (verified raw and through the base64 round-trip)"
    hash="$(openssl dgst -sha256 "$package" | awk '{print $NF}')"
    if ! printf '%s' "$hash" | grep -Eq '^[0-9a-f]{64}$'; then
      echo "[release-sign] REFUSED: no usable sha256 for $package (got '$hash')" >&2
      rm -f "$sig" "$package.sha256"
      status=1
      continue
    fi
    digest="$package.sha256"
    printf '%s  %s\n' "$hash" "$(basename "$package")" > "$digest"
    if [ "$(awk '{print $1}' "$digest")" = "$hash" ]; then
      echo "[release-sign] $digest"
    else
      echo "[release-sign] REFUSED: $digest did not read back as written" >&2
      rm -f "$digest"
      status=1
    fi
  else
    echo "[release-sign] REFUSED: $sig did not verify; leaving the previous .sig untouched" >&2
    rm -f "$sig"
    status=1
  fi
done
exit "$status"
