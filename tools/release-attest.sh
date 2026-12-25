#!/usr/bin/env bash
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

# Binds a release directory to the commit that produced it: writes attestation.json, signs it with the
# Ed25519 release key, and refuses anything that would make the evidence untrue.
#
#   tools/release-attest.sh <private-key> <dir> [--allow-dirty]
#
# What the document carries, and why each field is there:
#   * source.commit - the full 40-hex SHA a customer can diff against, not a tag that can be moved;
#   * source.tree   - clean or dirty, so a build from an uncommitted tree cannot pass as a release;
#   * artifacts[]   - name, size and sha256 of every package the directory serves;
#   * sbom          - name and sha256 of the dependency document that describes the same build;
#   * builder       - JDK, Maven, OS and UTC timestamp, enough to reproduce or to explain a difference.
#
# The signature is the same raw Ed25519 value, base64-wrapped, that UpgradePackage.verify accepts, and it
# is produced by tools/release-sign.sh rather than a second copy of that logic - the private key touches
# exactly one program in this repository. A dirty tree is refused by default because "which commit is
# this" is the whole point of the file; --allow-dirty records the fact instead of hiding it, for a local
# rehearsal.
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
key="${1:-}"
dir="${2:-}"
shift 2 2>/dev/null || true
allow_dirty=false
while [ "$#" -gt 0 ]; do
  case "$1" in
    --allow-dirty) allow_dirty=true; shift ;;
    *) echo "[release-attest] unknown option: $1" >&2; exit 2 ;;
  esac
done

if [ -z "$key" ] || [ -z "$dir" ]; then
  echo "usage: $0 <private-key> <dir> [--allow-dirty]" >&2
  exit 2
fi
[ -f "$key" ] || { echo "[release-attest] no such key: $key" >&2; exit 1; }
[ -d "$dir" ] || { echo "[release-attest] no such directory: $dir" >&2; exit 1; }
command -v python3 >/dev/null 2>&1 || { echo "[release-attest] python3 is required" >&2; exit 2; }

version="$(awk -F'[<>]' '/<version>/{print $3; exit}' "$root/pom.xml")"
commit="$(git -C "$root" rev-parse HEAD 2>/dev/null || true)"
[ -n "$commit" ] || { echo "[release-attest] not a git checkout: no commit to attest" >&2; exit 1; }
case "$commit" in
  *[!0-9a-f]*) echo "[release-attest] HEAD is not a 40-hex SHA: $commit" >&2; exit 1 ;;
esac
[ "${#commit}" -eq 40 ] || { echo "[release-attest] HEAD is not a full SHA: $commit" >&2; exit 1; }

branch="$(git -C "$root" rev-parse --abbrev-ref HEAD 2>/dev/null || echo detached)"
dirty=false
if [ -n "$(git -C "$root" status --porcelain 2>/dev/null)" ]; then
  dirty=true
fi
if [ "$dirty" = true ] && [ "$allow_dirty" != true ]; then
  echo "[release-attest] REFUSED: the working tree is dirty; commit first or pass --allow-dirty" >&2
  git -C "$root" status --short >&2
  exit 1
fi

# Exactly the delivered packages, the same rule release-verify applies: a stray archive is a release whose
# contents nobody agreed on.
archives=()
for component in access-gateway identity-access asset-operations pipeline-build aigc observability system-config audit-service agent runner; do
  matches=()
  for candidate in "$dir"/lightningpom-"$component"-"$version".tar.gz; do
    [ -f "$candidate" ] && matches+=("$candidate")
  done
  [ "${#matches[@]}" -eq 1 ] || {
    echo "[release-attest] REFUSED: expected one lightningpom-$component-$version.tar.gz in $dir, found ${#matches[@]}" >&2
    exit 1
  }
  archives+=("${matches[0]}")
done

sbom="$dir/lightningpom-$version.cdx.json"
[ -f "$sbom" ] || {
  echo "[release-attest] REFUSED: no $(basename "$sbom") beside the packages; run tools/sbom.sh first" >&2
  exit 1
}

jdk="$(java -version 2>&1 | head -1 | tr -d '"')"
maven="$(cd "$root" && ./mvnw -v 2>/dev/null | head -1 | tr -d '"' || echo unknown)"
built_at="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
host="$(uname -srm)"

attestation="$dir/attestation.json"
python3 - "$attestation" "$version" "$commit" "$branch" "$dirty" "$jdk" "$maven" "$host" "$built_at" \
  "$sbom" "${archives[@]}" <<'PY'
import hashlib
import json
import os
import sys

target, version, commit, branch, dirty, jdk, maven, host, built_at, sbom = sys.argv[1:11]
archives = sys.argv[11:]


def digest(path):
    sha = hashlib.sha256()
    with open(path, "rb") as handle:
        for block in iter(lambda: handle.read(1024 * 1024), b""):
            sha.update(block)
    return sha.hexdigest()


document = {
    "schema": 1,
    "product": "lightningpom",
    "version": version,
    "source": {
        "commit": commit,
        "branch": branch,
        "tree": "dirty" if dirty == "true" else "clean",
    },
    "builder": {
        "jdk": jdk,
        "maven": maven,
        "host": host,
        "builtAt": built_at,
    },
    "artifacts": [
        {
            "name": os.path.basename(path),
            "bytes": os.path.getsize(path),
            "sha256": digest(path),
        }
        for path in sorted(archives)
    ],
    "sbom": {
        "name": os.path.basename(sbom),
        "sha256": digest(sbom),
    },
}
with open(target, "w", encoding="utf-8") as handle:
    json.dump(document, handle, indent=2, sort_keys=True)
    handle.write("\n")
print(f"[release-attest] {target}: commit {commit} tree {document['source']['tree']} artifacts {len(archives)}")
PY

bash "$root/tools/release-sign.sh" "$key" "$attestation"
