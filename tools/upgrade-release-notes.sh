#!/usr/bin/env bash
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

# Prints the version ledger row for one version (upgrade centre P1, §11.6).
#
# The ledger is the carrier for release notes: `ReleaseInfo.notes` comes from the release source, and the
# Gitee Release body is where a release's explanation belongs. Publishing is a person's job, so this
# prints the row to paste rather than making the platform read the repository at runtime.
#
#   tools/upgrade-release-notes.sh 1.2.3
#
# Exits non-zero with the closest versions when the version has no row - a release nobody can explain is
# the gap the version-bump gate exists to close.
set -euo pipefail

ledger="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)/next-archtests/version-ledger.tsv"
version="${1:-}"

if [ ! -f "$ledger" ]; then
  echo "no ledger at $ledger" >&2
  exit 1
fi
if [ -z "$version" ]; then
  echo "usage: $0 <version>" >&2
  exit 2
fi

row=$(awk -F'\t' -v want="$version" '$1 == want { print $2 }' "$ledger")
if [ -z "$row" ]; then
  echo "version $version has no ledger row; the release notes would be empty." >&2
  echo "versions present:" >&2
  awk -F'\t' 'NR > 1 && $1 != "" { print "  " $1 }' "$ledger" >&2
  exit 1
fi

echo "$row"
