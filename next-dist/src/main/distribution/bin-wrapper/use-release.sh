#!/bin/sh
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

# Point current at one installed release. POSIX uses a symlink; Windows uses a junction.
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
[ $# -eq 1 ] || { echo "usage: use-release.sh <version>" >&2; exit 2; }
TARGET="$ROOT/releases/$1"
[ -d "$TARGET" ] || { echo "use-release.sh: no such release: $1" >&2; exit 1; }
rm -rf "$ROOT/current"
ln -s "releases/$1" "$ROOT/current"
echo "current -> releases/$1"
