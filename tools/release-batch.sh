#!/usr/bin/env bash
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

# The one command a release runs: build the delivered packages, describe what is inside them, bind them to
# the commit, sign, and verify the directory that will be uploaded.
#
#   tools/release-batch.sh <private-key> [--out <dir>] [--skip-build] [--allow-dirty]
#
# Why one command and not four lines in a pipeline file: the steps have an order that matters (the SBOM
# must exist before the attestation hashes it, the archives must be signed before --require-sha256 can
# pass) and every surface would have to repeat it. A pipeline that runs this script cannot drift from a
# release an operator ran by hand, and the two CI twins stay three lines each.
#
# The build is `package` with tests skipped: the gates are separate invocations and have already run
# against this commit; a release build that re-runs them would produce a different binary from the one
# the gates measured nothing about, and would take twenty minutes to do it. -Pstandalone is the delivery
# that ships the tar.gz set; the cluster profile is a different assembly.
#
# --skip-build exists for the rehearsal case: a directory that was just built and signed can be verified
# again without rebuilding it. It does not skip the attestation or the signature.
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
key="${1:-}"
shift || true
out=""
skip_build=false
allow_dirty=()

if [ -z "$key" ]; then
  echo "usage: $0 <private-key> [--out <dir>] [--skip-build] [--allow-dirty]" >&2
  exit 2
fi
[ -f "$key" ] || { echo "[release-batch] no such key: $key" >&2; exit 1; }

while [ "$#" -gt 0 ]; do
  case "$1" in
    --out)
      out="${2:-}"
      [ -n "$out" ] || { echo "[release-batch] --out needs a directory" >&2; exit 2; }
      shift 2
      ;;
    --skip-build)
      skip_build=true
      shift
      ;;
    --allow-dirty)
      allow_dirty=(--allow-dirty)
      shift
      ;;
    *)
      echo "[release-batch] unknown option: $1" >&2
      exit 2
      ;;
  esac
done

version="$(awk -F'[<>]' '/<version>/{print $3; exit}' "$root/pom.xml")"
[ -n "$out" ] || out="$root/target/release-$version"
mkdir -p "$out"

if [ "$skip_build" = false ]; then
  echo "[release-batch] building $version into next-dist/target"
  ( cd "$root" && ./mvnw -B -ntp -DskipTests -Pstandalone package )
fi

copied=0
for component in access-gateway identity-access asset-operations pipeline-build aigc observability system-config audit-service agent runner; do
  source_archive="$root/next-dist/target/lightningpom-$component-$version.tar.gz"
  if [ ! -f "$source_archive" ]; then
    echo "[release-batch] REFUSED: $source_archive is missing; run without --skip-build" >&2
    exit 1
  fi
  cp -f "$source_archive" "$out/"
  copied=$((copied + 1))
done
echo "[release-batch] $copied packages in $out"

bash "$root/tools/sbom.sh" "$out"
if [ "${#allow_dirty[@]}" -eq 0 ]; then
  bash "$root/tools/release-attest.sh" "$key" "$out"
else
  bash "$root/tools/release-attest.sh" "$key" "$out" --allow-dirty
fi

packages=()
for component in access-gateway identity-access asset-operations pipeline-build aigc observability system-config audit-service agent runner; do
  packages+=("$out/lightningpom-$component-$version.tar.gz")
done
bash "$root/tools/release-sign.sh" "$key" "${packages[@]}"

work="$(mktemp -d "${TMPDIR:-/tmp}/lightningpom-release-batch.XXXXXX")"
trap 'rm -rf "$work"' EXIT
openssl pkey -in "$key" -pubout -out "$work/trust.pem"
bash "$root/tools/release-verify.sh" --key "$work/trust.pem" --require-sha256 --require-attestation "$out"

echo "[release-batch] ready to upload: $out"
ls -1 "$out" | sed 's/^/[release-batch]   /'
