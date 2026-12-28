#!/usr/bin/env bash
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

# One-command orchestration for the standalone (SQLite, single-box) control plane.
#
#   bash tools/standalone-up.sh up       # build missing jars, start 8 JVMs, wait for readiness
#   bash tools/standalone-up.sh status   # pid and readiness of each service
#   bash tools/standalone-up.sh logs [service]
#   bash tools/standalone-up.sh down     # graceful stop (35s), then force
#
# This is the local evaluation/development entry point, not the production shape: production
# uses the next-dist systemd units or compose-cluster.yaml. All mutable state lives under
# work/standalone/ (override STANDALONE_HOME), including one shared SQLite database, one
# generated internal token, one shared asset credential key and per-service log files.
#
# Environment overrides:
#   STANDALONE_HOME             state/log/data directory (default: <repo>/work/standalone)
#   STANDALONE_JAR_DIR          directory holding next-*-<version>-exec.jar (skips target lookup)
#   STANDALONE_READY_TIMEOUT    seconds to wait for each readiness probe (default: 120)
#   STANDALONE_STOP_TIMEOUT     seconds to wait after SIGTERM before SIGKILL (default: 35)
#   STANDALONE_JAVA_OPTS        JVM flags (default: -Xms64m -Xmx512m -XX:+ExitOnOutOfMemoryError)
#   MVN                         Maven wrapper path (default: <repo>/mvnw)
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
STATE_HOME="${STANDALONE_HOME:-$ROOT/work/standalone}"
LOG_DIR="$STATE_HOME/logs"
RUN_DIR="$STATE_HOME/run"
DATA_DIR="$STATE_HOME/data"
JAR_DIR="${STANDALONE_JAR_DIR:-}"
MVN="${MVN:-$ROOT/mvnw}"
READY_TIMEOUT="${STANDALONE_READY_TIMEOUT:-120}"
STOP_TIMEOUT="${STANDALONE_STOP_TIMEOUT:-35}"
JAVA_OPTS="${STANDALONE_JAVA_OPTS:--Xms64m -Xmx512m -XX:+ExitOnOutOfMemoryError}"

# Identity goes first because it creates the bootstrap administrator on an empty user table;
# the gateway goes second because pipeline-build registers its stage callbacks with the
# gateway during startup and refuses to boot while that call fails; the remaining six then
# start in parallel.
SERVICES="identity-access access-gateway system-config audit-service observability asset-operations pipeline-build aigc"
STOP_ORDER="aigc pipeline-build asset-operations observability audit-service system-config access-gateway identity-access"
CORE_SERVICES="system-config audit-service observability asset-operations pipeline-build aigc"

service_module() {
  case "$1" in
    identity-access) printf '%s\n' next-identity-access ;;
    system-config) printf '%s\n' next-system-config ;;
    audit-service) printf '%s\n' next-audit-service ;;
    observability) printf '%s\n' next-observability ;;
    asset-operations) printf '%s\n' next-asset-operations ;;
    pipeline-build) printf '%s\n' next-pipeline-build ;;
    aigc) printf '%s\n' next-aigc ;;
    access-gateway) printf '%s\n' next-access-gateway ;;
    *) return 1 ;;
  esac
}

service_port() {
  case "$1" in
    identity-access) printf '%s\n' 18082 ;;
    system-config) printf '%s\n' 18087 ;;
    audit-service) printf '%s\n' 18088 ;;
    observability) printf '%s\n' 18086 ;;
    asset-operations) printf '%s\n' 18083 ;;
    pipeline-build) printf '%s\n' 18084 ;;
    aigc) printf '%s\n' 18085 ;;
    access-gateway) printf '%s\n' 18081 ;;
    *) return 1 ;;
  esac
}

pid_file() {
  printf '%s/%s.pid\n' "$RUN_DIR" "$1"
}

resolve_java() {
  if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
    JAVA_BIN="$JAVA_HOME/bin/java"
  else
    JAVA_BIN="$(command -v java || true)"
  fi
  if [ -z "$JAVA_BIN" ]; then
    echo "standalone-up: no java found; install JDK 25 or set JAVA_HOME" >&2
    exit 1
  fi
  local major
  major="$("$JAVA_BIN" -version 2>&1 | sed -n 's/.*version "\([0-9][0-9]*\).*/\1/p' | head -1)"
  if [ -n "$major" ] && [ "$major" -lt 25 ]; then
    echo "standalone-up: found Java $major but the services require JDK 25+" >&2
    exit 1
  fi
}

jar_for() {
  local module="$1"
  local candidate
  if [ -n "$JAR_DIR" ]; then
    for candidate in "$JAR_DIR/$module-"*-exec.jar "$JAR_DIR/$module.jar"; do
      if [ -f "$candidate" ]; then
        printf '%s\n' "$candidate"
        return 0
      fi
    done
    return 1
  fi
  for candidate in "$ROOT/$module/target/$module-"*-exec.jar; do
    if [ -f "$candidate" ]; then
      printf '%s\n' "$candidate"
      return 0
    fi
  done
  return 1
}

all_jars_present() {
  local svc module
  for svc in $SERVICES; do
    module="$(service_module "$svc")"
    jar_for "$module" >/dev/null || return 1
  done
  return 0
}

ensure_jars() {
  if all_jars_present; then
    return 0
  fi
  if [ "$NO_BUILD" = "1" ]; then
    echo "standalone-up: service jars are missing and --no-build was given; build with:" >&2
    echo "  ./mvnw -B -ntp -Pstandalone -DskipTests -pl next-identity-access,next-system-config,next-audit-service,next-observability,next-asset-operations,next-pipeline-build,next-aigc,next-access-gateway -am package" >&2
    return 1
  fi
  echo "standalone-up: building the eight service jars (first run only)..."
  ( cd "$ROOT" && "$MVN" -B -ntp -Pstandalone -DskipTests \
      -pl next-identity-access,next-system-config,next-audit-service,next-observability,next-asset-operations,next-pipeline-build,next-aigc,next-access-gateway \
      -am package )
}

ensure_token() {
  if [ -n "${LIGHTNINGPOM_INTERNAL_TOKEN:-}" ]; then
    TOKEN="$LIGHTNINGPOM_INTERNAL_TOKEN"
    return 0
  fi
  local file="$DATA_DIR/internal-token"
  if [ -s "$file" ]; then
    TOKEN="$(cat "$file")"
  else
    mkdir -p "$DATA_DIR"
    if command -v openssl >/dev/null 2>&1; then
      TOKEN="$(openssl rand -hex 32)"
    else
      TOKEN="$(od -An -N32 -tx1 /dev/urandom | tr -d ' \n')"
    fi
    ( umask 077; printf '%s\n' "$TOKEN" > "$file" )
  fi
}

export_shared_environment() {
  export LIGHTNINGPOM_DB="jdbc:sqlite:$DATA_DIR/lightningpom.db"
  export LIGHTNINGPOM_ASSET_CREDENTIAL_KEY_FILE="$DATA_DIR/asset-credential.key"
  export LIGHTNINGPOM_SYSTEM_BACKUP_DIR="$DATA_DIR/backups"
  export LIGHTNINGPOM_TRANSFER_SPOOL="$DATA_DIR/spool"
  export LIGHTNINGPOM_INTERNAL_TOKEN="$TOKEN"
  export LIGHTNINGPOM_COOKIE_SECURE="${LIGHTNINGPOM_COOKIE_SECURE:-false}"
  export LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_LOGIN="${LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_LOGIN:-admin}"
  export LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_PASSWORD="${LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_PASSWORD:-admin1234567}"
  export LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_REQUIRE_PASSWORD_CHANGE="${LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_REQUIRE_PASSWORD_CHANGE:-true}"
}

is_running() {
  local file pid
  file="$(pid_file "$1")"
  if [ ! -s "$file" ]; then
    return 1
  fi
  pid="$(cat "$file")"
  kill -0 "$pid" 2>/dev/null
}

health_ok() {
  local port
  port="$(service_port "$1")"
  curl -fsS --max-time 2 "http://127.0.0.1:$port/actuator/health/readiness" 2>/dev/null | grep -q '"status":"UP"'
}

start_one() {
  local svc="$1"
  if is_running "$svc"; then
    echo "$svc already running (pid $(cat "$(pid_file "$svc")"))"
    return 0
  fi
  local module jar port
  module="$(service_module "$svc")"
  if ! jar="$(jar_for "$module")"; then
    echo "standalone-up: no jar for $module; run without --no-build or build the reactor first" >&2
    return 1
  fi
  port="$(service_port "$svc")"
  mkdir -p "$LOG_DIR" "$RUN_DIR" "$DATA_DIR"
  (
    cd "$ROOT"
    LIGHTNINGPOM_LOG_FILE="$LOG_DIR/$svc.log" SERVER_PORT="$port" \
      nohup "$JAVA_BIN" $JAVA_OPTS -jar "$jar" >>"$LOG_DIR/$svc.out" 2>&1 &
    echo $! > "$(pid_file "$svc")"
  )
  echo "started $svc on $port (pid $(cat "$(pid_file "$svc")"))"
}

wait_ready() {
  local svc="$1" deadline now
  deadline=$(( $(date +%s) + READY_TIMEOUT ))
  while :; do
    if ! is_running "$svc"; then
      echo "standalone-up: $svc exited during startup; last lines:" >&2
      tail -n 40 "$LOG_DIR/$svc.out" >&2 2>/dev/null || true
      tail -n 40 "$LOG_DIR/$svc.log" >&2 2>/dev/null || true
      return 1
    fi
    if health_ok "$svc"; then
      echo "$svc ready on $(service_port "$svc")"
      return 0
    fi
    now=$(date +%s)
    if [ "$now" -ge "$deadline" ]; then
      echo "standalone-up: $svc not ready after ${READY_TIMEOUT}s; see $LOG_DIR/$svc.log" >&2
      return 1
    fi
    sleep 1
  done
}

cmd_up() {
  resolve_java
  ensure_token
  mkdir -p "$LOG_DIR" "$RUN_DIR" "$DATA_DIR"
  export_shared_environment
  if ! ensure_jars; then
    return 1
  fi
  trap 'echo; echo "standalone-up: interrupted; stopping services"; cmd_down >/dev/null 2>&1 || true; exit 130' INT TERM
  if ! start_one identity-access || ! wait_ready identity-access; then
    cmd_down >/dev/null 2>&1 || true
    return 1
  fi
  if ! start_one access-gateway || ! wait_ready access-gateway; then
    cmd_down >/dev/null 2>&1 || true
    return 1
  fi
  local svc
  for svc in $CORE_SERVICES; do
    if ! start_one "$svc"; then
      cmd_down >/dev/null 2>&1 || true
      return 1
    fi
  done
  for svc in $CORE_SERVICES; do
    if ! wait_ready "$svc"; then
      cmd_down >/dev/null 2>&1 || true
      return 1
    fi
  done
  trap - INT TERM
  echo
  echo "LightningPom standalone is ready: http://127.0.0.1:18081"
  echo "  login:    $LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_LOGIN / $LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_PASSWORD"
  echo "  state:    $DATA_DIR"
  echo "  logs:     $LOG_DIR"
  echo "  stop:     bash tools/standalone-up.sh down"
  if [ "$LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_REQUIRE_PASSWORD_CHANGE" = "true" ]; then
    echo "  note:     the bootstrap password is published; the first sign-in must change it"
  fi
}

cmd_down() {
  local svc file pid waited
  for svc in $STOP_ORDER; do
    file="$(pid_file "$svc")"
    if [ ! -s "$file" ]; then
      continue
    fi
    pid="$(cat "$file")"
    if kill -0 "$pid" 2>/dev/null; then
      echo "stopping $svc (pid $pid)"
      kill -TERM "$pid" 2>/dev/null || true
      waited=0
      while kill -0 "$pid" 2>/dev/null && [ "$waited" -lt "$STOP_TIMEOUT" ]; do
        sleep 1
        waited=$((waited + 1))
      done
      if kill -0 "$pid" 2>/dev/null; then
        echo "force killing $svc (pid $pid)"
        kill -KILL "$pid" 2>/dev/null || true
      fi
    fi
    rm -f "$file"
  done
  echo "standalone services stopped"
}

cmd_status() {
  local svc file pid health
  printf '%-18s %-6s %-8s %s\n' SERVICE PORT PID HEALTH
  for svc in $SERVICES; do
    file="$(pid_file "$svc")"
    if is_running "$svc"; then
      pid="$(cat "$file")"
      if health_ok "$svc"; then
        health="UP"
      else
        health="STARTING"
      fi
    else
      pid="-"
      health="DOWN"
    fi
    printf '%-18s %-6s %-8s %s\n' "$svc" "$(service_port "$svc")" "$pid" "$health"
  done
}

cmd_logs() {
  local svc="${1:-}"
  if [ -n "$svc" ]; then
    service_module "$svc" >/dev/null || { echo "unknown service: $svc" >&2; return 2; }
    tail -n 100 -f "$LOG_DIR/$svc.log" "$LOG_DIR/$svc.out"
  else
    if ! ls "$LOG_DIR"/*.log >/dev/null 2>&1; then
      echo "no logs under $LOG_DIR" >&2
      return 1
    fi
    tail -n 50 -f "$LOG_DIR"/*.log
  fi
}

usage() {
  echo "usage: bash tools/standalone-up.sh {up [--no-build]|down|status|logs [service]}" >&2
  exit 2
}

NO_BUILD=0
command_name="${1:-}"
if [ "$#" -gt 0 ]; then
  shift
fi
case "$command_name" in
  up)
    if [ "${1:-}" = "--no-build" ]; then
      NO_BUILD=1
    elif [ "$#" -gt 0 ]; then
      usage
    fi
    cmd_up
    ;;
  down) cmd_down ;;
  status) cmd_status ;;
  logs) cmd_logs "${1:-}" ;;
  *) usage ;;
esac
