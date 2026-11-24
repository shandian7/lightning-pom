#!/usr/bin/env bash
# Verifies a release before it is published, or after it has been downloaded back from the channel.
#
#   tools/release-verify.sh --key upgrade-trust.pem [<dir>]
#   tools/release-verify.sh --key upgrade-trust.pem --remote owner/repo@v0.0.3
#
# Local mode checks the three delivered tar.gz beside their .sig (and .sha256 when present). Remote
# mode reads the Gitee release through the same API shape GiteeReleaseChannel uses, downloads the
# assets into a temporary directory, then runs the same checks. `--require-sha256` turns a missing
# sidecar into a failure; the executor itself treats it as optional because Ed25519 is the mandatory
# check.
#
# The checks are the ones a customer's upgrade depends on:
#   * exactly one archive per component, no -recheck witness;
#   * one version across all three;
#   * each .sig verifies against the supplied public key;
#   * each .sha256 (when present) matches the bytes;
#   * the archive root is bin/current/releases and nothing else;
#   * the release directory exists, carries the version, and its start.sh/stop.sh are executable
#     POSIX shell.
#
# It needs openssl, tar, sh and one of shasum/sha256sum. Remote mode also needs curl and python3.
# The token, when set, is GITEE_TOKEN; it is only used for the release list and the downloads.
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
components=(control-plane agent runner)
work="$(mktemp -d "${TMPDIR:-/tmp}/lightningpom-release-verify.XXXXXX")"
trap 'rm -rf "$work"' EXIT

key=""
dir=""
remote=""
require_sha=false

usage() {
  cat >&2 <<'EOF'
usage: tools/release-verify.sh --key <public-key.pem> [<dir>]
       tools/release-verify.sh --key <public-key.pem> --remote <owner/repo@vX.Y.Z> [--require-sha256]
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
    case "$name" in
      lightningpom-control-plane-*) version_here="${name#lightningpom-control-plane-}" ;;
      lightningpom-agent-*) version_here="${name#lightningpom-agent-}" ;;
      lightningpom-runner-*) version_here="${name#lightningpom-runner-}" ;;
      *) fail "unexpected archive name: $name" ;;
    esac
    version_here="${version_here%.tar.gz}"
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
  python3 - "$json" "$tag" "$version" "${components[@]}" > "$work/assets.tsv" <<'PY'
import json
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
  verify_dir "$work/downloads"
}

if [ -n "$remote" ]; then
  download_release "$remote"
else
  verify_dir "$dir"
fi
note "all checks passed"
