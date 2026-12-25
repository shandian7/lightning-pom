#!/usr/bin/env bash
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

# Verifies a release before it is published, or after it has been downloaded back from the channel.
#
#   tools/release-verify.sh --key upgrade-trust.pem [<dir>]
#   tools/release-verify.sh --key upgrade-trust.pem --remote owner/repo@v0.0.3
#
# Local mode checks each delivered tar.gz beside its .sig (and .sha256 when present). Remote
# mode reads the Gitee release through the same API shape GiteeReleaseChannel uses, downloads the
# assets into a temporary directory, then runs the same checks. `--require-sha256` turns a missing
# sidecar into a failure; the executor itself treats it as optional because Ed25519 is the mandatory
# check.
#
# The checks are the ones a customer's upgrade depends on:
#   * exactly one archive per component, no -recheck witness;
#   * one version across every archive;
#   * each .sig verifies against the supplied public key;
#   * each .sha256 (when present) matches the bytes;
#   * the archive root is bin/current/releases and nothing else;
#   * the release directory exists, carries the version, and its start.sh/stop.sh are executable
#     POSIX shell;
#   * with --require-attestation, attestation.json verifies against the key, names a full commit SHA,
#     and its artifact and SBOM hashes are the bytes in the directory (both directions: an unlisted
#     archive and a listed-but-absent one are both failures).
#
# It needs openssl, tar, sh and one of shasum/sha256sum. Remote mode also needs curl and python3, and
# --require-attestation needs python3 in local mode too.
# The token, when set, is GITEE_TOKEN; it is only used for the release list and the downloads.
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
components=(access-gateway identity-access asset-operations pipeline-build aigc observability system-config audit-service agent runner)
work="$(mktemp -d "${TMPDIR:-/tmp}/lightningpom-release-verify.XXXXXX")"
trap 'rm -rf "$work"' EXIT

key=""
dir=""
remote=""
require_sha=false
require_attestation=false

usage() {
  cat >&2 <<'EOF'
usage: tools/release-verify.sh --key <public-key.pem> [<dir>] [--require-sha256] [--require-attestation]
       tools/release-verify.sh --key <public-key.pem> --remote <owner/repo@vX.Y.Z> [--require-sha256] [--require-attestation]
EOF
}

fail() {
  echo "[release-verify] $*" >&2
  exit 1
}

note() {
  echo "[release-verify] $*"
}

while [ "$#" -gt 0 ]; do
  case "$1" in
    --key)
      key="${2:-}"
      shift 2
      ;;
    --remote)
      remote="${2:-}"
      shift 2
      ;;
    --require-sha256)
      require_sha=true
      shift
      ;;
    --require-attestation)
      require_attestation=true
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    -*)
      usage
      fail "unknown option: $1"
      ;;
    *)
      [ -z "$dir" ] || fail "only one directory may be named"
      dir="$1"
      shift
      ;;
  esac
done

[ -n "$key" ] || { usage; exit 2; }
[ -f "$key" ] || fail "no such public key: $key"
[ -z "$remote" ] || [ -z "$dir" ] || fail "choose local <dir> or --remote, not both"
if [ -z "$dir" ] && [ -z "$remote" ]; then
  dir="$root/next-dist/target"
fi

hash_of() {
  if command -v shasum >/dev/null 2>&1; then
    shasum -a 256 "$1" | awk '{print $1}'
  elif command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | awk '{print $1}'
  else
    fail "neither shasum nor sha256sum is on PATH"
  fi
}

# The attestation is the only part of this check that names a commit: the signature says the document is
# ours, and the document says which tree produced these bytes. Both directions are asserted - an archive
# the document does not list is a package nobody attested, and an entry with no file is a claim the
# directory cannot back.
verify_attestation() {
  local dir="$1" version="$2"
  local attestation="$dir/attestation.json" sig="$dir/attestation.json.sig"
  [ -f "$attestation" ] || fail "missing attestation.json (--require-attestation)"
  [ -f "$sig" ] || fail "missing attestation.json.sig (--require-attestation)"
  if ! base64 -d < "$sig" > "$work/attestation.raw.sig" 2>/dev/null; then
    cp "$sig" "$work/attestation.raw.sig"
  fi
  if ! openssl pkeyutl -verify -pubin -inkey "$key" -rawin -in "$attestation" \
      -sigfile "$work/attestation.raw.sig" >/dev/null 2>&1; then
    fail "attestation.json.sig does not verify against $key"
  fi
  python3 - "$attestation" "$dir" "$version" <<'PY'
import hashlib
import json
import os
import re
import sys

path, directory, version = sys.argv[1], sys.argv[2], sys.argv[3]
document = json.load(open(path, encoding="utf-8"))
problems = []

if document.get("version") != version:
    problems.append(f"the document says version {document.get('version')}, the directory serves {version}")

source = document.get("source") or {}
commit = source.get("commit", "")
if not re.fullmatch(r"[0-9a-f]{40}", commit):
    problems.append(f"source.commit is '{commit}', not a full 40-hex SHA")
if source.get("tree") not in ("clean", "dirty"):
    problems.append(f"source.tree is '{source.get('tree')}', not clean or dirty")

listed = {entry.get("name"): entry for entry in document.get("artifacts", [])}
present = {
    name
    for name in os.listdir(directory)
    if name.endswith(".tar.gz") and not name.endswith("-recheck.tar.gz")
}
for name in sorted(set(listed) - present):
    problems.append(f"the document lists {name}, which is not in the directory")
for name in sorted(present - set(listed)):
    problems.append(f"{name} is in the directory but the document does not attest it")


def sha256(path):
    sha = hashlib.sha256()
    with open(path, "rb") as handle:
        for block in iter(lambda: handle.read(1024 * 1024), b""):
            sha.update(block)
    return sha.hexdigest()


for name in sorted(set(listed) & present):
    path = os.path.join(directory, name)
    entry = listed[name]
    if entry.get("sha256") != sha256(path):
        problems.append(f"{name}: the document records a different sha256")
    if entry.get("bytes") != os.path.getsize(path):
        problems.append(f"{name}: the document records a different size")

sbom = document.get("sbom") or {}
if not sbom.get("name"):
    problems.append("the document names no SBOM")
else:
    sbom_path = os.path.join(directory, sbom["name"])
    if not os.path.isfile(sbom_path):
        problems.append(f"the SBOM {sbom['name']} is absent")
    elif sbom.get("sha256") != sha256(sbom_path):
        problems.append(f"{sbom['name']}: the document records a different sha256")

if problems:
    sys.exit("[release-verify] attestation is not usable: " + "; ".join(problems))

print(f"[release-verify] attestation: commit {commit} tree {source.get('tree')} "
      f"artifacts {len(listed)} sbom {sbom['name']}")
PY
}

verify_dir() {
  local dir="$1"
  local archives=()
  local component matches real f name version version_here sig digest expected actual base top script
  shopt -s nullglob

  for component in "${components[@]}"; do
    matches=( "$dir"/lightningpom-"$component"-*.tar.gz )
    [ "${#matches[@]}" -gt 0 ] || fail "no lightningpom-$component-*.tar.gz in $dir"
    real=()
    for f in "${matches[@]}"; do
      case "$f" in
        *-recheck.tar.gz) ;;
        *) real+=( "$f" ) ;;
      esac
    done
    [ "${#real[@]}" -eq 1 ] || fail "expected one lightningpom-$component-*.tar.gz in $dir, found ${#real[@]}"
    archives+=( "${real[0]}" )
  done

  version=""
  for f in "${archives[@]}"; do
    name="$(basename "$f")"
    version_here="${name#lightningpom-}"
    version_here="${version_here%.tar.gz}"
    for component in "${components[@]}"; do
      case "$version_here" in
        "$component"-*) version_here="${version_here#"$component"-}" ;;
      esac
    done
    if [ -z "$version" ]; then
      version="$version_here"
    elif [ "$version" != "$version_here" ]; then
      fail "archives carry different versions: $version vs $version_here"
    fi
  done
  note "version $version: ${#archives[@]} archives"

  for f in "${archives[@]}"; do
    sig="$f.sig"
    [ -f "$sig" ] || fail "missing $(basename "$sig")"
    if ! base64 -d < "$sig" > "$work/raw.sig" 2>/dev/null; then
      cp "$sig" "$work/raw.sig"
    fi
    if ! openssl pkeyutl -verify -pubin -inkey "$key" -rawin -in "$f" -sigfile "$work/raw.sig" >/dev/null 2>&1; then
      fail "$(basename "$sig") does not verify against $key"
    fi
    note "$(basename "$f"): signature verified"

    digest="$f.sha256"
    if [ -f "$digest" ]; then
      expected="$(awk 'NR == 1 { print $1 }' "$digest")"
      actual="$(hash_of "$f")"
      [ "$expected" = "$actual" ] || fail "$(basename "$digest") says $expected but the package is $actual"
      note "$(basename "$f"): sha256 $actual"
    elif [ "$require_sha" = true ]; then
      fail "missing $(basename "$digest") (--require-sha256)"
    else
      echo "[release-verify] WARNING: $(basename "$digest") is missing; Ed25519 is the only integrity check" >&2
    fi

    base="$work/extract-$(basename "$f" .tar.gz)"
    mkdir -p "$base"
    tar -xzf "$f" -C "$base"
    local package_root=""
    for candidate in "$base"/*/; do
      [ -d "$candidate" ] || continue
      package_root="${candidate%/}"
      break
    done
    [ -n "$package_root" ] || fail "$(basename "$f") has no base directory"
    top="$(cd "$package_root" && ls -A | sort)"
    [ "$top" = "$(printf '%s\n' bin current releases)" ] || fail \
      "$(basename "$f") root holds '$top', not bin/current/releases"
    [ -d "$package_root/releases/$version" ] || fail "$(basename "$f") has no releases/$version"
    [ -f "$package_root/current" ] || fail "$(basename "$f") has no current pointer"
    grep -Fq "$version" "$package_root/releases/$version/VERSION" 2>/dev/null \
      || fail "$(basename "$f") VERSION does not name $version"
    for script in start.sh stop.sh; do
      [ -f "$package_root/releases/$version/bin/$script" ] \
        || fail "$(basename "$f") has no releases/$version/bin/$script"
      [ -x "$package_root/releases/$version/bin/$script" ] \
        || fail "$(basename "$f") releases/$version/bin/$script is not executable"
      sh -n "$package_root/releases/$version/bin/$script" \
        || fail "$(basename "$f") releases/$version/bin/$script is not POSIX shell"
    done
    note "$(basename "$f"): layout and scripts verified"
  done

  if [ "$require_attestation" = true ]; then
    verify_attestation "$dir" "$version"
  fi
}

download_asset() {
  local url="$1" target="$2"
  if [ -n "${GITEE_TOKEN:-}" ]; then
    curl -fsSL --max-time 300 -H "Authorization: token $GITEE_TOKEN" -o "$target" "$url"
  else
    curl -fsSL --max-time 300 -o "$target" "$url"
  fi
}

download_release() {
  local spec="$1" repo tag version json name url
  case "$spec" in
    *@*) ;;
    *) fail "--remote needs owner/repo@vX.Y.Z" ;;
  esac
  repo="${spec%@*}"
  tag="${spec##*@}"
  [ -n "$repo" ] || fail "--remote needs an owner/repo before @"
  [ -n "$tag" ] || fail "--remote needs a tag after @"
  case "$tag" in
    v*) ;;
    *) tag="v$tag" ;;
  esac
  version="${tag#v}"
  json="$work/release.json"
  local list=(curl -fsS --max-time 60)
  if [ -n "${GITEE_TOKEN:-}" ]; then
    list+=(-H "Authorization: token $GITEE_TOKEN")
  fi
  "${list[@]}" "${GITEE_API:-https://gitee.com/api/v5}/repos/$repo/releases?per_page=100" -o "$json" \
    || fail "the release list could not be read from $repo"
  REQUIRE_ATTESTATION="${require_attestation}" python3 - "$json" "$tag" "$version" "${components[@]}" \
    > "$work/assets.tsv" <<'PY'
import json
import os
import sys

data = json.load(open(sys.argv[1], encoding="utf-8"))
tag = sys.argv[2]
version = sys.argv[3]
components = sys.argv[4:]
release = next((row for row in data if row.get("tag_name") == tag), None)
if release is None:
    sys.exit(f"no release {tag}")
assets = {
    item.get("name"): item.get("browser_download_url", "")
    for item in release.get("assets", release.get("attachments", []))
}
for component in components:
    name = f"lightningpom-{component}-{version}.tar.gz"
    for suffix in ("", ".sig", ".sha256"):
        if name + suffix in assets and assets[name + suffix]:
            print(f"{name}{suffix}\t{assets[name + suffix]}")
# The attestation names the commit; when the caller requires it, its absence is a failed check rather
# than a quieter release, so the names are listed here and the download below fails loudly.
if os.environ.get("REQUIRE_ATTESTATION") == "true":
    for name in ("attestation.json", "attestation.json.sig"):
        if name in assets and assets[name]:
            print(f"{name}\t{assets[name]}")
PY

  mkdir -p "$work/downloads"
  while IFS=$'\t' read -r name url; do
    [ -n "$name" ] || continue
    download_asset "$url" "$work/downloads/$name" || fail "could not download $name"
  done < "$work/assets.tsv"

  local component
  for component in "${components[@]}"; do
    name="lightningpom-$component-$version.tar.gz"
    grep -Fq "$name"$'\t' "$work/assets.tsv" || fail "release $tag has no $name"
    grep -Fq "$name.sig"$'\t' "$work/assets.tsv" || fail "release $tag has no $name.sig"
  done
  if [ "$require_attestation" = true ]; then
    grep -Fq "attestation.json"$'\t' "$work/assets.tsv" \
      || fail "release $tag has no attestation.json (--require-attestation)"
    grep -Fq "attestation.json.sig"$'\t' "$work/assets.tsv" \
      || fail "release $tag has no attestation.json.sig (--require-attestation)"
  fi
  verify_dir "$work/downloads"
}

if [ -n "$remote" ]; then
  download_release "$remote"
else
  verify_dir "$dir"
fi
note "all checks passed"
