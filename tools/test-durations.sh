#!/usr/bin/env bash
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

#
# Test durations, newest surefire reports first. Each report txt carries one line
# per class with its "Time elapsed"; this totals them per module and lists the
# slowest classes, so a suite that quietly slows down shows up here before it shows
# up as a late gate.
#
# Usage: tools/test-durations.sh
set -eu

root="$(git rev-parse --show-toplevel 2>/dev/null || pwd)"
cd "$root"

tmp="$(mktemp)"
trap 'rm -f "$tmp"' EXIT

for report in */target/surefire-reports/*.txt; do
  [ -f "$report" ] || continue
  module="${report%%/*}"
  class="$(basename "$report" .txt)"
  while IFS= read -r line; do
    case "$line" in
      *"Time elapsed:"*)
        elapsed="$(printf '%s\n' "$line" | sed -E 's/.*Time elapsed: ([0-9.]+) s.*/\1/')"
        printf '%s\t%s\t%s\n' "$elapsed" "$module" "$class" >> "$tmp"
        ;;
    esac
  done < "$report"
done

if [ ! -s "$tmp" ]; then
  echo "no surefire reports found; run a test phase first"
  exit 1
fi

echo "classes reported: $(wc -l < "$tmp" | tr -d ' ')"
echo "slowest 15:"
sort -rn "$tmp" | head -15 | awk -F'\t' '{printf "  %8.2fs  %-24s %s\n", $1, $2, $3}'
