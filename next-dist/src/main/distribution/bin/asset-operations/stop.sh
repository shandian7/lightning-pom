#!/bin/sh
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

# Stop the packaged asset-operations service.
#
# TERM, then wait. No KILL: a request that is mid-transaction on the audit chain or mid-spool on a
# transfer is better left to the shutdown hooks than cut off, and an operator who wants to force it
# can say so themselves.
set -eu

APP_HOME=${LIGHTNINGPOM_APP_HOME:-$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)}
PID_FILE="$APP_HOME/run/asset-operations.pid"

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
echo "asset-operations service stopped (pid $PID, after ${waited}s)"
