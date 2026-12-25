# 0010: Audit targets, own-trail scope and tamper evidence

- **Status:** Accepted

## Context

Each tenant has an append-only hash-chained audit log. Operators need to answer "what
happened to this account or resource" without granting broad audit-read permissions, and
a reader must be able to distinguish a short tail from the full chain.

## Decision

- Every audit row records actor, action, target and bounded detail; secrets and file
  contents are never written. Actions come from a single vocabulary inventory.
- The self-scoped `/api/v1/me/events` route derives the caller's target addresses from
  the authenticated principal for both `user/<id>` and `user/<login>` forms. It returns
  no `target` field and needs no `READ_AUDIT` capability. Login names that resemble a
  canonical account id are refused at creation so the two address spaces cannot collide.
- The self trail walks from the newest end and keeps at most fifty own rows; `eventsRead`
  reports rows inspected and `complete=false` means the walk stopped before reaching the
  chain head. It is exempt from password-rotation blocking, like the rest of the
  recovery surface, and returns no invented actor names when a principal cannot be
  resolved.
- Chain integrity is checked by recomputing hashes and links from the anchor. A
  per-instance gap counter and warning event surface write failures where the business
  transaction rolled back after a command was already dispatched.

## Consequences

- Reading one's own events never requires audit-wide authorization and never widens into
  another account's rows.
- Audit readers must treat page-level `intact` as page evidence and call the health route
  for whole-chain verification.
- New audited actions require vocabulary, target and detail-whitelist inventory updates.
