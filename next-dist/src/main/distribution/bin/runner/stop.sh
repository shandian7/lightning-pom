#!/bin/sh
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

# Stop the packaged runner.
#
# TERM, then wait. This one matters more than it looks: the runner registers a shutdown hook that
# interrupts its runner, so a clean stop is what closes the session and lets any command it was
# supervising finish or get reaped. A KILL here can leave a child process on this machine that
# nobody owns any more, so the script will not do it for you.
set -eu

APP_HOME=${LIGHTNINGPOM_APP_HOME:-$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)}
PID_FILE="$APP_HOME/run/runner.pid"

if [ ! -s "$PID_FILE" ]; then
    echo "stop.sh: not running (no pid file at $PID_FILE)" >&2
    exit 1
fi

PID=$(cat "$PID_FILE")
if ! kill -0 "$PID" 2>/dev/null; then
    echo "stop.sh: pid $PID is already gone; dropping the stale pid file"
    rm -f "$PID_FILE"
    exit 0
fi

kill "$PID"
waited=0
while kill -0 "$PID" 2>/dev/null && [ "$waited" -lt 30 ]; do
    sleep 1
    waited=$((waited + 1))
done

if kill -0 "$PID" 2>/dev/null; then
    echo "stop.sh: pid $PID is still up after ${waited}s; it was not killed from here" >&2
    exit 1
fi

rm -f "$PID_FILE"
echo "runner stopped (pid $PID, after ${waited}s)"
