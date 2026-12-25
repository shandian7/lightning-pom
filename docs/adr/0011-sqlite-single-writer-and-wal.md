# 0011: SQLite single-writer mode and WAL settings

- **Status:** Accepted

## Context

Standalone deployments use one SQLite database shared by multiple service processes on a
single host. Concurrent writes from several processes can produce `SQLITE_BUSY` errors or
interleaved behavior that differs from the MySQL/PostgreSQL cluster stores.

## Decision

- Standalone mode is a single-box deployment: all service processes share one database
  file, one asset credential key and the internal-call token. It is not a clustered
  database.
- SQLite runs in WAL mode with a bounded busy timeout and single-writer-friendly
  transactions. Write paths use short transactions and rely on database constraints for
  invariants that MySQL/PostgreSQL also enforce.
- Database dialect differences are isolated in adapters and verified by migration,
  constraint, index and dialect parity inventories. Tests that require a live MySQL or
  PostgreSQL server skip visibly unless their connection properties are supplied.
- Backups use SQLite's consistent snapshot mechanism; cluster databases require the
  operator's own dump tooling.

## Consequences

- Horizontal scaling requires the cluster profile with MySQL or PostgreSQL, not multiple
  standalone writers over a network filesystem.
- New SQL must declare its dialect behavior and pass the parity gates.
- The single-box Compose deployment is documented as evaluation/personal use, while
  production uses `next-dist` service units or the cluster Compose topology.
