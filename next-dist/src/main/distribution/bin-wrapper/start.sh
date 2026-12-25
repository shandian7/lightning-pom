#!/bin/sh
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

# Stable outer entry point: follow the current release pointer, never a version-specific path.
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
if [ -x "$ROOT/current/bin/start.sh" ]; then
    LIGHTNINGPOM_APP_HOME="$ROOT" exec "$ROOT/current/bin/start.sh" "$@"
fi
if [ ! -f "$ROOT/current" ]; then
    echo "start.sh: no current release pointer under $ROOT" >&2
    exit 1
fi
VERSION=$(cat "$ROOT/current")
LIGHTNINGPOM_APP_HOME="$ROOT" exec "$ROOT/releases/$VERSION/bin/start.sh" "$@"
