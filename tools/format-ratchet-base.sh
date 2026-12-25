#!/usr/bin/env bash
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

# Prints the ref Spotless should ratchet against.
#
# This is the single entry point for the ratchet base, called by every CI job and by the local
# gate commands. The platform differences live here rather than in a pipeline file or the POM
# default. Decision, in order:
#
#   1. GitHub push (github.event.before) -> the exact pre-push tip, so a multi-commit push checks
#      every pushed commit's files; HEAD~1 would only check the last one.
#   2. `origin/main` resolves -> origin/main, the local gate's base: every commit not yet pushed
#      is checked, which is the primary coverage everywhere the ref exists.
#   3. otherwise (Gitee Go checks out with --depth=1, so both refs above are absent) -> fetch one
#      parent of the checked-out commit, then HEAD~1; a backstop that checks the last commit.
#   4. otherwise -> an empty base, which makes Spotless check the whole tree. The tree is kept
#      spotless-clean, so the fallback is a real check, not a silent pass; diagnostics above say why.
#
# Everything the caller needs goes to stdout (one ref); diagnostics go to stderr so command
# substitution captures only the ref.
set -euo pipefail

{
  echo "[ratchet-debug] pwd=$(pwd)"
  echo "[ratchet-debug] script=$0"
  echo "[ratchet-debug] head=$(git rev-parse --short HEAD 2>/dev/null || echo none)"
  echo "[ratchet-debug] origin/main=$(git rev-parse --short origin/main 2>/dev/null || echo MISSING)"
  echo "[ratchet-debug] head~1=$(git rev-parse --short 'HEAD~1' 2>/dev/null || echo MISSING)"
  echo "[ratchet-debug] commits=$(git rev-list --count HEAD 2>/dev/null || echo 0)"
} >&2

if [ -n "${GITHUB_EVENT_PATH:-}" ] && [ -f "${GITHUB_EVENT_PATH}" ]; then
  before=$(sed -n 's/.*"before"[[:space:]]*:[[:space:]]*"\([0-9a-f]\{7,40\}\)".*/\1/p' "$GITHUB_EVENT_PATH" | head -n 1)
  if [ -n "$before" ] && [ "$before" != "0000000000000000000000000000000000000000" ]; then
    echo "$before"
    exit 0
  fi
fi

if git rev-parse --verify --quiet origin/main >/dev/null; then
  echo "origin/main"
  exit 0
fi

if ! git rev-parse --verify --quiet 'HEAD~1' >/dev/null; then
  echo "[ratchet-debug] origin/main and head~1 missing; fetching one parent of HEAD" >&2
  if git fetch --depth=2 origin "$(git rev-parse HEAD)" >&2 \
      && git rev-parse --verify --quiet 'HEAD~1' >/dev/null; then
    echo "HEAD~1"
    exit 0
  fi
  echo "[ratchet-debug] head~1 unavailable; falling back to the full-tree format check" >&2
  # An empty base makes Spotless check every file. The tree is kept spotless-clean, so this is a real
  # check rather than disabling the gate; the old exit-1 path made the command substitution empty by
  # accident and turned a shallow-checkout problem into an unexplained red build.
  echo ""
  exit 0
fi
echo "HEAD~1"
