#!/usr/bin/env bash
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

# Disposable PostgreSQL 17 + pgvector backup/restore drill for the cluster upgrade channel.
#
# It starts an isolated pgvector/pgvector:pg17 container on an ephemeral loopback port,
# creates a small schema that includes a vector column, runs tools/postgres-backup.sh against
# it, restores the custom-format dump into a second database with pg_restore, and compares
# row counts and content fingerprints between source and restored databases. The container
# and temporary dump are removed on exit unless DRILL_KEEP=1.
#
# Requirements: docker, pg_dump/pg_restore/psql with a client major version >= 17 (the host
# client is used deliberately: the production backup command runs on the host too).
#
# Environment:
#   PGVECTOR_IMAGE   container image (default: pgvector/pgvector:pg17)
#   DRILL_CONTAINER  container name (default: lightningpom-pg-drill-<pid>)
#   DRILL_KEEP       1 keeps the container and dump directory for inspection
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
IMAGE="${PGVECTOR_IMAGE:-pgvector/pgvector:pg17}"
CONTAINER="${DRILL_CONTAINER:-lightningpom-pg-drill-$$}"
BACKUP_SCRIPT="$ROOT/tools/postgres-backup.sh"
DB_USER="lightningpom"
DB_PASSWORD="drill-password"
SOURCE_DB="lightningpom_drill_source"
RESTORED_DB="lightningpom_drill_restored"
KEEP="${DRILL_KEEP:-0}"
TMP_DIR="$(mktemp -d "${TMPDIR:-/tmp}/lightningpom-pg-drill.XXXXXX")"

cleanup() {
  if [ "$KEEP" = "1" ]; then
    echo "drill: keeping container $CONTAINER and directory $TMP_DIR" >&2
  else
    docker rm -f "$CONTAINER" >/dev/null 2>&1 || true
    rm -rf "$TMP_DIR"
  fi
}
trap cleanup EXIT

need() {
  if ! command -v "$1" >/dev/null 2>&1; then
    echo "drill: missing required command: $1" >&2
    exit 2
  fi
}

need docker
need psql
need pg_dump
need pg_restore
if [ ! -f "$BACKUP_SCRIPT" ]; then
  echo "drill: backup script not found: $BACKUP_SCRIPT" >&2
  exit 2
fi

CLIENT_MAJOR="$(pg_dump --version | sed -n 's/.* \([0-9][0-9]*\)\..*/\1/p')"
if [ -z "$CLIENT_MAJOR" ] || [ "$CLIENT_MAJOR" -lt 17 ]; then
  echo "drill: pg_dump major ${CLIENT_MAJOR:-unknown} is older than the PostgreSQL 17 server; install a newer client" >&2
  exit 2
fi

echo "drill: starting $IMAGE as $CONTAINER"
docker run -d --rm --name "$CONTAINER" \
  -e POSTGRES_USER="$DB_USER" \
  -e POSTGRES_PASSWORD="$DB_PASSWORD" \
  -e POSTGRES_DB="$SOURCE_DB" \
  -p 127.0.0.1::5432 \
  "$IMAGE" >/dev/null

PORT="$(docker port "$CONTAINER" 5432/tcp | head -1 | sed 's/.*://')"
if [ -z "$PORT" ]; then
  echo "drill: could not determine the container's published port" >&2
  exit 1
fi
echo "drill: PostgreSQL is on 127.0.0.1:$PORT"

export PGPASSWORD="$DB_PASSWORD"
export PGHOST="127.0.0.1"
export PGPORT="$PORT"
export PGUSER="$DB_USER"

READY=0
for attempt in $(seq 1 60); do
  if psql -d "$SOURCE_DB" -Atqc 'SELECT 1' >/dev/null 2>&1; then
    READY=1
    break
  fi
  if [ "$(docker inspect -f '{{.State.Running}}' "$CONTAINER" 2>/dev/null || printf false)" != "true" ]; then
    echo "drill: container exited before becoming ready" >&2
    docker logs "$CONTAINER" >&2 || true
    exit 1
  fi
  sleep 1
done
if [ "$READY" != "1" ]; then
  echo "drill: PostgreSQL did not become ready in 60s" >&2
  exit 1
fi

psql -v ON_ERROR_STOP=1 -d "$SOURCE_DB" >/dev/null <<'SQL'
CREATE EXTENSION IF NOT EXISTS vector;
CREATE TABLE drill_item (
  id integer PRIMARY KEY,
  name text NOT NULL,
  embedding vector(3) NOT NULL
);
INSERT INTO drill_item (id, name, embedding) VALUES
  (1, 'alpha', '[1,2,3]'),
  (2, 'beta', '[4,5,6]'),
  (3, 'gamma', '[7,8,9]');
CREATE TABLE drill_audit (
  seq bigint PRIMARY KEY,
  detail text NOT NULL
);
INSERT INTO drill_audit (seq, detail) VALUES
  (1, 'before-upgrade'),
  (2, 'upgrade-requested');
SQL

fingerprint() {
  psql -At -v ON_ERROR_STOP=1 -d "$1" -c "SELECT
    (SELECT count(*) FROM drill_item) || ':' ||
    (SELECT count(*) FROM drill_audit) || ':' ||
    (SELECT coalesce(md5(string_agg(id::text || ':' || name || ':' || embedding::text, ',' ORDER BY id)), '') FROM drill_item) || ':' ||
    (SELECT coalesce(md5(string_agg(seq::text || ':' || detail, ',' ORDER BY seq)), '') FROM drill_audit)"
}

SOURCE_FP="$(fingerprint "$SOURCE_DB")"
if [ -z "$SOURCE_FP" ]; then
  echo "drill: source fingerprint is empty" >&2
  exit 1
fi

DUMP_DIR="$TMP_DIR/backups"
mkdir -p "$DUMP_DIR"
DUMP_PATH="$(PG_BACKUP_DIR="$DUMP_DIR" PG_DATABASE_URL="postgresql://$DB_USER@127.0.0.1:$PORT/$SOURCE_DB" bash "$BACKUP_SCRIPT")"
if [ -z "$DUMP_PATH" ] || [ ! -s "$DUMP_PATH" ]; then
  echo "drill: backup script did not produce a non-empty dump" >&2
  exit 1
fi
if ! pg_restore --list "$DUMP_PATH" >/dev/null 2>&1; then
  echo "drill: pg_restore cannot read the produced archive" >&2
  exit 1
fi

psql -v ON_ERROR_STOP=1 -d postgres -c "CREATE DATABASE $RESTORED_DB" >/dev/null
pg_restore --clean --if-exists --no-owner --no-privileges --exit-on-error \
  -h 127.0.0.1 -p "$PORT" -U "$DB_USER" -d "$RESTORED_DB" "$DUMP_PATH" >/dev/null

RESTORED_FP="$(fingerprint "$RESTORED_DB")"
if [ "$SOURCE_FP" != "$RESTORED_FP" ]; then
  echo "drill: fingerprint mismatch" >&2
  echo "  source:   $SOURCE_FP" >&2
  echo "  restored: $RESTORED_FP" >&2
  exit 1
fi

VECTOR_EXT="$(psql -At -d "$RESTORED_DB" -c "SELECT extversion FROM pg_extension WHERE extname = 'vector'")"
if [ -z "$VECTOR_EXT" ]; then
  echo "drill: restored database is missing the pgvector extension" >&2
  exit 1
fi

DUMP_BYTES="$(wc -c < "$DUMP_PATH" | tr -d ' ')"
echo "PostgreSQL restore drill PASS"
echo "  image:       $IMAGE"
echo "  backup:      $(basename "$DUMP_PATH") (${DUMP_BYTES} bytes)"
echo "  source:      $SOURCE_FP"
echo "  restored:    $RESTORED_FP"
echo "  vector ext:  $VECTOR_EXT"
