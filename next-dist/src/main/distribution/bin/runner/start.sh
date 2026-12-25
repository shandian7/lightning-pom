#!/bin/sh
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

# Start the packaged runner.
#
# `java -jar` is enough because the agent's manifest names the jars in app/lib/ beside it - which is
# the whole reason this archive keeps them separate instead of shading one jar: the manifest is a
# measured artifact (HANDOFF §10), a relocation would be a guess.
#
# The runner refuses to run without a server to talk to, so this script says so before backgrounding
# a process that would die immediately and leave a dead pid file behind. Everything given here goes
# to the runner: --server= --name= [--code=] [--data=] [--allow-insecure-ws]. --server is the WHOLE
# session URL - host and port alone is not it, and a value with no ws:// or wss:// scheme is refused
# at startup. One that carries the scheme but not the path still enrolls and then never opens the
# session; the daemon logs a WARNING naming the endpoint after three failed attempts, so read
# logs/runner.log rather than waiting for a session that is not coming.
set -eu

RELEASE_HOME=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
# The outer wrapper passes the install root so run/logs/pid stay at APP_HOME even while the jar lives
# under releases/<version>/. A direct flat call has no wrapper and both roots are the same.
APP_HOME=${LIGHTNINGPOM_APP_HOME:-$RELEASE_HOME}
RUN_DIR="$APP_HOME/run"
LOG_FILE="$APP_HOME/logs/runner.log"
PID_FILE="$RUN_DIR/runner.pid"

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
# Stable name first: the release directory holds next-runner.jar, and a version bump must not
# require editing this script. The glob is the flat-layout fallback for packages built before
# releases/ - a name that does not match the packaged artifact is a package that cannot start.
for candidate in "$RELEASE_HOME"/app/next-runner.jar "$RELEASE_HOME"/app/next-runner-*.jar; do
    if [ -f "$candidate" ]; then
        JAR=$candidate
        break
    fi
done
if [ -z "$JAR" ]; then
    echo "start.sh: no packaged runner jar in $RELEASE_HOME/app" >&2
    exit 1
fi

have_server=0
for argument in "$@"; do
    case "$argument" in
        --server=*) have_server=1 ;;
    esac
done
if [ "$have_server" -ne 1 ]; then
    echo "start.sh: the runner needs --server=<the full session URL, e.g. wss://host:port/api/v1/agent/session> (plain ws:// only for loopback) and --name=<this machine>" >&2
    exit 1
fi

mkdir -p "$RUN_DIR" "$APP_HOME/logs"

if [ -s "$PID_FILE" ] && kill -0 "$(cat "$PID_FILE")" 2>/dev/null; then
    echo "start.sh: already running as pid $(cat "$PID_FILE")" >&2
    exit 1
fi

nohup "$JAVA" -jar "$JAR" "$@" >>"$LOG_FILE" 2>&1 &
echo $! >"$PID_FILE"
echo "runner started as pid $(cat "$PID_FILE"), log: $LOG_FILE"
