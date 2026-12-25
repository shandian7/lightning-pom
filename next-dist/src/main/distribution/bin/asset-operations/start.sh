#!/bin/sh
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

# Start the packaged asset-operations service.
#
# Everything an operator can tune is a flag or an environment variable (HANDOFF §2 and §9), so this
# script deliberately bakes in none of them; anything given here goes to the application:
#     bin/start.sh --server.port=18083 --spring.datasource.url=...
# It needs a Java and the jar this archive shipped - nothing else, and specifically not Maven.
set -eu

RELEASE_HOME=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
# The outer wrapper passes the install root so run/logs/pid stay at APP_HOME even while the jar lives
# under releases/<version>/. A direct flat call has no wrapper and both roots are the same.
APP_HOME=${LIGHTNINGPOM_APP_HOME:-$RELEASE_HOME}
RUN_DIR="$APP_HOME/run"
LOG_FILE="$APP_HOME/logs/asset-operations.log"
PID_FILE="$RUN_DIR/asset-operations.pid"

JAVA=""
if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
    JAVA="$JAVA_HOME/bin/java"
else
    JAVA=$(command -v java || true)
fi
if [ -z "$JAVA" ]; then
    echo "start.sh: no java found; this package needs Java 25 or newer" >&2
    exit 1
fi

JAR=""
# Stable name first: the release directory holds next-asset-operations.jar, and a version bump
# must not require editing this script. The glob is the flat-layout fallback for packages built
# before releases/ - a name that does not match the packaged artifact is a package that cannot start.
for candidate in "$RELEASE_HOME"/app/next-asset-operations.jar "$RELEASE_HOME"/app/next-asset-operations-*-exec.jar; do
    if [ -f "$candidate" ]; then
        JAR=$candidate
        break
    fi
done
if [ -z "$JAR" ]; then
    echo "start.sh: no packaged asset-operations service jar in $RELEASE_HOME/app" >&2
    exit 1
fi

mkdir -p "$RUN_DIR" "$APP_HOME/logs"

if [ -s "$PID_FILE" ] && kill -0 "$(cat "$PID_FILE")" 2>/dev/null; then
    echo "start.sh: already running as pid $(cat "$PID_FILE")" >&2
    exit 1
fi

nohup "$JAVA" -jar "$JAR" "$@" >>"$LOG_FILE" 2>&1 &
echo $! >"$PID_FILE"
echo "asset-operations service started as pid $(cat "$PID_FILE"), log: $LOG_FILE"
