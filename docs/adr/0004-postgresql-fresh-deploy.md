# 0004: PostgreSQL fresh-deploy migrations and parity exemptions

- **Status:** Accepted

## Context

SQLite and MySQL carry the full historical migration chain, including in-place table
rebuilds. Reproducing every historical rebuild on PostgreSQL is costly, and the supported
PostgreSQL deployment model is a fresh database created from the current schema baseline
followed by increments.

Parity still matters: a slice added to SQLite/MySQL must not silently disappear from
PostgreSQL.

## Decision

- PostgreSQL deployments are fresh-deploy only. They start from a terminal-state baseline
  and apply PostgreSQL increments; there is no in-place upgrade path equivalent to the
  historical SQLite/MySQL chain.
- Every SQLite/MySQL migration slice above the PostgreSQL baseline boundary must be named
  by a PostgreSQL increment or listed in `postgresql-parity-exemptions.tsv` with a reason.
- Migration files are immutable for checksum purposes. Corrections ship as new migrations;
  the schema parity, constraint/index inventory and destructive-migration review gates
  run on all three dialects.
- Existing PostgreSQL installations are recreated from backup rather than migrated step by
  step.

## Consequences

- A new schema change needs coordinated SQLite, MySQL and PostgreSQL work plus inventory
  updates.
- Operators must take a backup before replacing a PostgreSQL deployment with a new
  baseline.
- The exemption registry is checked for stale entries and must shrink when parity catches
  up.
