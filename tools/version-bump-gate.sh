#!/usr/bin/env bash
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

# Refuses a version bump with nothing behind it (读法 A of the upgrade-centre plan §11).
#
# Why this gate exists: "check for updates" is only honest if the version number maps to a content change.
# A release whose number moved and whose code did not is a fake upgrade, and the tag/pom drift it lets in
# makes the version ledger lie. The judgement is deliberately mechanical (读法 A) - "what counts as an
# explanation" is a rule that would false-red once and then be ignored, which is worse than no gate.
#
# Judgement, in order:
#   1. Read the root pom's <project><version> at the base ref and at HEAD. Unchanged -> pass (this also
#      covers a pure alignment of the 15 <parent><version> literals, which is not a bump).
#   2. Changed -> require a substantive change in a file that is not a pom. Comments and blank lines do
#      not count: adding a line of comment to get past a "more than one file" rule is the bypass this
#      closes.
#   3. Documentation-only changes do not count either - otherwise the gate is decoration.
#
# The base ref comes from the same entry point Spotless uses, so the hook, the local gate and CI all judge
# the same range.
set -euo pipefail

root=pom.xml
base=$(./tools/format-ratchet-base.sh)
if [ -z "$base" ]; then
  echo "[version-bump] no base ref available; nothing to compare, passing" >&2
  exit 0
fi

version_at() {
  git show "$1:$root" 2>/dev/null \
    | sed -n 's:^[[:space:]]*<version>\(.*\)</version>.*:\1:p' \
    | head -n 1
}

old=$(version_at "$base")
new=$(version_at "HEAD")
if [ -z "$old" ] || [ -z "$new" ]; then
  echo "[version-bump] could not read the root version at $base or HEAD; passing" >&2
  exit 0
fi
if [ "$old" = "$new" ]; then
  echo "[version-bump] root version unchanged ($new); nothing to judge"
  exit 0
fi

# mapfile is a bash 4 builtin; macOS ships 3.2 and the gate dies there with "command not found",
# which under set -e refuses a push whose only sin was bumping the version. Fill the array by hand.
changed=()
while IFS= read -r file; do
  changed+=("$file")
done < <(git diff --name-only "$base" -- . ':(exclude)**/pom.xml' ':(exclude)docs/**' || true)
if [ "${#changed[@]}" -eq 0 ]; then
  echo "[version-bump] REFUSED: the version moved $old -> $new and no non-pom file changed." >&2
  echo "[version-bump] a bump with nothing behind it is a fake release; restore the code change or revert the version." >&2
  exit 1
fi

# A substantive line is an added line that is not blank and not a comment. The marker list is deliberately
# small and explicit; an unknown comment style is a false green, not a false red, and the CI-side inventory
# test is the floor this hook cannot be.
substantive=$(git diff -U0 "$base" -- "${changed[@]}" \
  | awk '
      /^\+\+\+ / { next }
      /^\+/     { line = substr($0, 2); gsub(/^[ \t]+|[ \t]+$/, "", line);
                  if (line == "") next;
                  if (line ~ /^\/\//) next;
                  if (line ~ /^#/)  next;
                  if (line ~ /^\*/)  next;
                  if (line ~ /^<!--/) next;
                  if (line ~ /^--/)  next;
                  print line }
    ' \
  | wc -l)
if [ "$substantive" -eq 0 ]; then
  echo "[version-bump] REFUSED: the version moved $old -> $new and the only non-pom changes are comments or blank lines." >&2
  exit 1
fi

echo "[version-bump] $old -> $new with $substantive substantive changed line(s); accepted"
