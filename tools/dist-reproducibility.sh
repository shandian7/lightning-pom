#!/usr/bin/env bash
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

#
# The tar.gz byte gate: two clean builds of the same tree into two different directories,
# four hashes, one line of evidence. This is the repeatable form of the measurement
# recorded by hand (four builds, eight archives, two hashes), and it is what the
# in-build recheck pair cannot prove - a descriptor that embeds the build clock would still
# produce two identical archives inside one Maven invocation.
#
# Why two directories rather than the same one twice: a recipe can leak an absolute path into
# the archive, and `clean` in one directory cannot make that visible. The two copies also make
# the run independent of whatever target/ the working tree happens to carry.
#
# Usage: tools/dist-reproducibility.sh [work-dir]
#   work-dir defaults to a fresh directory under $TMPDIR. The two builds and their logs stay
#   there; the script prints that path so a failure can be read without re-running anything.
#
# It needs rsync, a JDK 25 and a Maven on PATH. It builds with tests skipped on purpose: this
# gate is about the bytes of the delivery, and the test gates are separate invocations.
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
work="${1:-$(mktemp -d "${TMPDIR:-/tmp}/lightningpom-dist-repro.XXXXXX")}"
mkdir -p "$work"

# A digest that came back empty must fail the run, not compare equal to another empty one: without pipefail
# the pipeline's status is cut's, so a missing or failing hasher used to print equal=true and exit 0.
hash_of() {
  local tool digest
  if command -v shasum >/dev/null 2>&1; then
    tool="shasum -a 256"
  elif command -v sha256sum >/dev/null 2>&1; then
    tool="sha256sum"
  else
    echo "[dist-repro] neither shasum nor sha256sum is on PATH" >&2
    return 1
  fi
  digest="$($tool "$1" | cut -d' ' -f1)"
  if ! printf '%s' "$digest" | grep -Eq '^[0-9a-f]{64}$'; then
    echo "[dist-repro] $tool produced no usable digest for $1: '$digest'" >&2
    return 1
  fi
  printf '%s' "$digest"
}

archive_of() {
  # The primary archive, not the -recheck witness beside it.
  find "$1/next-dist/target" -maxdepth 1 -type f -name "lightningpom-$2-*.tar.gz" \
    ! -name '*-recheck.tar.gz' -print -quit
}

echo "tree:  $root"
echo "work:  $work"

ratchet="$(bash tools/format-ratchet-base.sh)"

for tree in one two; do
  dir="$work/$tree"
  rm -rf "$dir"
  mkdir -p "$dir"
  # .git travels with the copy, and the build passes the same ratchet-base script the other gates
  # use: a tree without a resolvable base fails at ref resolution instead of reporting a format
  # result, and the script keeps that resolution identical everywhere.
  rsync -a \
    --exclude 'target/' \
    --exclude 'node_modules/' \
    --exclude '.idea/' \
    --exclude '.DS_Store' \
    "$root/" "$dir/"
  echo "--- build $tree: $dir"
  if ! ( cd "$dir" && ./mvnw -B -ntp -DskipTests -Pstandalone -Dspotless.ratchetFrom="$ratchet" clean package > "$work/$tree.log" 2>&1 ); then
    echo "build $tree failed; last 40 lines of $work/$tree.log:" >&2
    tail -40 "$work/$tree.log" >&2
    exit 1
  fi
done

status=0
summary=""
for component in access-gateway identity-access asset-operations pipeline-build aigc observability system-config audit-service agent runner; do
  first="$(archive_of "$work/one" "$component")"
  second="$(archive_of "$work/two" "$component")"
  if [ -z "$first" ] || [ -z "$second" ]; then
    echo "[dist-repro] $component archive missing (one='${first:-}', two='${second:-}')" >&2
    status=1
    continue
  fi
  first_hash="$(hash_of "$first")"
  second_hash="$(hash_of "$second")"
  summary="$summary $component=$first_hash"
  if [ "$first_hash" != "$second_hash" ]; then
    echo "[dist-repro] $component differs: $first_hash vs $second_hash" >&2
    status=1
  fi
done

if [ "$status" -eq 0 ]; then
  echo "[dist-repro] builds=2 trees=one,two$summary equal=true"
  echo "logs: $work/one.log $work/two.log"
else
  echo "[dist-repro] builds=2 equal=false - the same tree did not reproduce its archives" >&2
fi
exit "$status"
