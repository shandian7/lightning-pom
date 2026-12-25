#!/bin/sh
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

# Stable outer restart entry point: stop the running release, then start the one the text `current`
# pointer names. Both edges go through the outer start.sh/stop.sh, which already follow current, so this script
# never hard-codes a version and stays correct across an upgrade's pointer swap.
#
# Called by the control plane's RestartHook after it has switched `current` to the new version. A zero exit
# means the restart was requested; the NEW process declares the upgrade's outcome through UpgradeOutcomeReporter
# once it is up. Exiting non-zero here makes the executor keep the job in HEALTH_CHECK until its window expires.
set -u
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)

VERSION=$(cat "$ROOT/current" 2>/dev/null | tr -d '\r\n')
if [ -z "$VERSION" ]; then
    echo "restart.sh: no current release pointer under $ROOT" >&2
    exit 1
fi
if [ ! -f "$ROOT/releases/$VERSION/bin/start.sh" ]; then
    echo "restart.sh: current names $VERSION but releases/$VERSION/bin/start.sh is missing" >&2
    exit 1
fi

# Stop is best-effort: the release being replaced may already be down (a first install, or a previous crash),
# and a stop that reports "not running" must not block the start that brings the new release up.
"$ROOT/bin/stop.sh" >/dev/null 2>&1 || true

# Start is the real answer: the outer start.sh reads current again and launches exactly the version we checked.
if ! "$ROOT/bin/start.sh" >/dev/null 2>&1; then
    echo "restart.sh: start.sh refused to launch release $VERSION" >&2
    exit 1
fi
echo "restart.sh: restarted release $VERSION"
