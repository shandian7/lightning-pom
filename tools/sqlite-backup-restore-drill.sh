#!/usr/bin/env bash
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

# Disposable standalone (SQLite) backup/restore drill through the platform HTTP API.
#
# It boots tools/standalone-up.sh in a throwaway STANDALONE_HOME with a fresh SQLite database,
# signs in as the bootstrap administrator, creates an encrypted platform backup, restores it
# into the staging directory, verifies the staged SQLite file with PRAGMA integrity_check and
# table-count parity against the live database, then deletes the backup. Everything under the
# throwaway directory and the eight JVMs are cleaned up on exit.
#
# Requirements: the standalone service jars (standalone-up.sh builds them when missing), JDK 25,
# Node (for JSON parsing), curl and sqlite3. Ports 18081-18088 must be free.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
STATE="$(mktemp -d "${TMPDIR:-/tmp}/lightningpom-sqlite-drill.XXXXXX")"
COOKIE="$STATE/cookies.txt"
BASE="http://127.0.0.1:${LIGHTNINGPOM_PORT:-18081}"
LOGIN="${LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_LOGIN:-admin}"
PASSWORD="${LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_PASSWORD:-admin1234567}"

cleanup() {
  STANDALONE_HOME="$STATE" bash "$ROOT/tools/standalone-up.sh" down >/dev/null 2>&1 || true
  rm -rf "$STATE"
}
trap cleanup EXIT

need() {
  if ! command -v "$1" >/dev/null 2>&1; then
    echo "drill: missing required command: $1" >&2
    exit 2
  fi
}

need curl
need node
need sqlite3

json_field() {
  FIELD="$1" node -e '
    let s = "";
    process.stdin.on("data", (d) => { s += d; });
    process.stdin.on("end", () => {
      let v = JSON.parse(s);
      for (const key of process.env.FIELD.split(".")) v = v[key];
      process.stdout.write(v === undefined || v === null ? "" : String(v));
    });
  '
}

if command -v openssl >/dev/null 2>&1; then
  BACKUP_KEY="$(openssl rand -base64 32)"
else
  BACKUP_KEY="$(node -e 'process.stdout.write(require("crypto").randomBytes(32).toString("base64"))')"
fi

export STANDALONE_HOME="$STATE"
export LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_LOGIN="$LOGIN"
export LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_PASSWORD="$PASSWORD"
export LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_REQUIRE_PASSWORD_CHANGE=false
export LIGHTNINGPOM_SYSTEM_BACKUP_KEY="$BACKUP_KEY"

start_stack() {
  if ! bash "$ROOT/tools/standalone-up.sh" up >"$STATE/standalone-up.log" 2>&1; then
    echo "drill: standalone stack failed to start:" >&2
    tail -n 60 "$STATE/standalone-up.log" >&2 || true
    exit 1
  fi
}

csrf_token() {
  curl -fsS -b "$COOKIE" -c "$COOKIE" "$BASE/api/v1/csrf" | json_field token
}

sign_in() {
  rm -f "$COOKIE"
  curl -fsS -c "$COOKIE" "$BASE/api/v1/csrf" >/dev/null
  local token
  token="$(csrf_token)"
  curl -fsS -b "$COOKIE" -c "$COOKIE" \
    -H "X-CSRF-TOKEN: $token" \
    -H 'Content-Type: application/json' \
    -d "{\"loginName\":\"$LOGIN\",\"password\":\"$PASSWORD\"}" \
    "$BASE/api/v1/login" >"$STATE/login.json"
  # Login may rotate the session; take the CSRF token that belongs to the signed-in session.
  TOKEN="$(csrf_token)"
}

echo "drill: starting standalone stack under $STATE"
start_stack
sign_in
ADMIN_ID="$(json_field id <"$STATE/login.json")"
if [ -z "$ADMIN_ID" ]; then
  echo "drill: login response did not carry an account id" >&2
  exit 1
fi

# The bootstrap account is a tenant OWNER, not a platform administrator; the deployment grants the
# platform-admin flag by account id at identity-access startup, so restart with that id configured.
export LIGHTNINGPOM_PLATFORM_ADMIN_USER="$ADMIN_ID"
bash "$ROOT/tools/standalone-up.sh" down >/dev/null 2>&1
start_stack
sign_in
if [ "$(json_field id <"$STATE/login.json")" != "$ADMIN_ID" ]; then
  echo "drill: restart changed the bootstrap account id" >&2
  exit 1
fi

CREATE_JSON="$(curl -fsS -b "$COOKIE" -c "$COOKIE" \
  -H "X-CSRF-TOKEN: $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"note":"sqlite-backup-restore-drill"}' \
  "$BASE/api/v1/system/backups")"
ID="$(printf '%s' "$CREATE_JSON" | json_field id)"
STATUS="$(printf '%s' "$CREATE_JSON" | json_field status)"
SIZE="$(printf '%s' "$CREATE_JSON" | json_field sizeBytes)"
SHA="$(printf '%s' "$CREATE_JSON" | json_field sha256)"
if [ -z "$ID" ] || [ "$STATUS" != "READY" ] || [ "${SIZE:-0}" -le 0 ]; then
  echo "drill: backup create did not produce a READY artifact: $CREATE_JSON" >&2
  exit 1
fi
if [ "${#SHA}" -ne 64 ]; then
  echo "drill: backup sha256 is not a 64-char digest: $SHA" >&2
  exit 1
fi
SEALED="$STATE/data/backups/$ID.lightningpombak"
if [ ! -s "$SEALED" ]; then
  echo "drill: sealed backup file is missing: $SEALED" >&2
  exit 1
fi

RESTORE_JSON="$(curl -fsS -b "$COOKIE" -c "$COOKIE" \
  -H "X-CSRF-TOKEN: $TOKEN" \
  -X POST \
  "$BASE/api/v1/system/backups/$ID/restore")"
RESTART="$(printf '%s' "$RESTORE_JSON" | json_field restartRequired)"
if [ "$RESTART" != "true" ]; then
  echo "drill: restore did not report restartRequired=true: $RESTORE_JSON" >&2
  exit 1
fi

STAGING="$STATE/data/backups/restore/$ID"
if [ ! -s "$STAGING/RESTORE-REQUIRED.txt" ] || [ ! -s "$STAGING/database.db" ]; then
  echo "drill: restore staging is incomplete under $STAGING" >&2
  exit 1
fi
INTEGRITY="$(sqlite3 "$STAGING/database.db" 'PRAGMA integrity_check;')"
if [ "$INTEGRITY" != "ok" ]; then
  echo "drill: staged database failed integrity_check: $INTEGRITY" >&2
  exit 1
fi
LIVE_TABLES="$(sqlite3 "$STATE/data/lightningpom.db" "SELECT count(*) FROM sqlite_master WHERE type='table';")"
STAGED_TABLES="$(sqlite3 "$STAGING/database.db" "SELECT count(*) FROM sqlite_master WHERE type='table';")"
if [ "$LIVE_TABLES" != "$STAGED_TABLES" ]; then
  echo "drill: table count mismatch: live=$LIVE_TABLES staged=$STAGED_TABLES" >&2
  exit 1
fi

curl -fsS -o /dev/null -b "$COOKIE" -c "$COOKIE" \
  -H "X-CSRF-TOKEN: $TOKEN" \
  -X DELETE \
  "$BASE/api/v1/system/backups/$ID"
if [ -e "$SEALED" ]; then
  echo "drill: DELETE left the sealed backup file behind: $SEALED" >&2
  exit 1
fi

echo "SQLite backup/restore drill PASS"
echo "  backup id:     $ID"
echo "  sealed bytes:  $SIZE"
echo "  sha256:        ${SHA:0:16}..."
echo "  staging:       $STAGING"
echo "  integrity:     $INTEGRITY"
echo "  tables:        live=$LIVE_TABLES staged=$STAGED_TABLES"
