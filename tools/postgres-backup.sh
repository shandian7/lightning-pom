#!/usr/bin/env bash
# Copyright 2026 LightningPom contributors
# SPDX-License-Identifier: Apache-2.0

# PostgreSQL backup for the upgrade-precondition channel.
#
# Contract with lightningpom.upgrade.backup-command: progress goes to stderr, the last (and
# only) stdout line is the dump path, and a non-zero exit means no usable backup. Credentials
# belong in PGPASSFILE (mode 0600), never on the command line.
#
# Environment:
#   PG_BACKUP_DIR       output directory (default: /var/backups/lightningpom)
#   PG_DATABASE_URL     connection string/URI; falls back to PGDATABASE (default: lightningpom_cluster)
#   PGPASSFILE          libpq password file
#   PGHOST/PGPORT/PGUSER standard libpq variables
#   PG_DUMP_BIN         pg_dump executable (default: pg_dump)
set -euo pipefail

DB="${PG_DATABASE_URL:-${PGDATABASE:-lightningpom_cluster}}"
STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
OUT="${PG_BACKUP_DIR:-/var/backups/lightningpom}/postgres-${STAMP}.dump"
DUMP_BIN="${PG_DUMP_BIN:-pg_dump}"

mkdir -p "$(dirname "$OUT")"
(
  umask 077
  "$DUMP_BIN" \
    --format=custom \
    --no-owner \
    --no-privileges \
    --dbname="$DB" \
    --file="$OUT" >&2
)
test -s "$OUT"
printf '%s\n' "$OUT"
