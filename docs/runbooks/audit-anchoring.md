# Audit anchoring

The audit trail is a per-tenant SHA-256 chain: every row's hash covers its own fields and the previous row's
hash. Editing a row in place breaks every link above it, and `GET /api/v1/audit/health` reports the first
sequence that no longer verifies.

That check has two blind spots, and both are available to anyone who can write to the database:

- **A consistent rewrite.** Edit a row and recompute every hash above it. The links are all correct, so the
  chain verifies; the history is a lie.
- **A truncated tail.** Delete the newest rows and move the head row back. A prefix of a valid chain is a valid
  chain.

Nothing inside the database can close either hole, because the same credentials that rewrote the rows can
rewrite the hashes. An **anchor** closes them by stating the same fact somewhere else: at a given moment,
tenant *T*'s chain ended at sequence *S* with hash *H*. Anchors are appended on a timer, never edited, and
compared later against what the database now says.

## Enabling it

Anchoring is off by default. The control plane does not start writing state beside the database on its own, and
a deployment that believes it is anchoring while nothing is written is worse off than one that knows it is not.

```bash
LIGHTNINGPOM_AUDIT_ANCHOR_DIRECTORY=/var/lib/lightningpom/audit-anchors
```

Point that at a volume the **database administrator does not control**. That sentence is the whole mechanism: if
the anchor directory and the database are the same account's, the witness shares the fate of the rows it is
supposed to outlive. A write-once mount, a different host, or a directory shipped to a log collector all keep the
two surfaces apart.

| Key | Default | Meaning |
|---|---|---|
| `LIGHTNINGPOM_AUDIT_ANCHOR_DIRECTORY` | blank (disabled) | Where the per-tenant witness files are appended |
| `LIGHTNINGPOM_AUDIT_ANCHOR_SCAN_MILLIS` | `900000` | How often each tenant's head is witnessed |
| `LIGHTNINGPOM_AUDIT_ANCHOR_INITIAL_DELAY_MILLIS` | `120000` | Delay before the first pass after start |

The interval bounds how much of the tail a rewrite can cover before a witness exists. Fifteen minutes is one
append and one `fsync` per tenant per pass; shortening it costs almost nothing.

When the directory is blank the scheduler logs, once per start and at warning level, that no chain has an outside
witness. That line is the honest state of an unanchored deployment - do not filter it out.

## What the files look like

One file per tenant, `<tenant-id>.anchor`, plain text so an auditor with a shell and no build of this project can
read it:

```
# lightningpom audit anchor log v1: seq<TAB>hash<TAB>epochMillis
41	6f1c...e9	1764715200000
57	aa03...41	1764716100000
```

Each line was forced to the device before the write returned, so a line that is visible survived a crash. Lines
are only ever appended. A line that would contradict an earlier one - a lower sequence, or a different hash at a
sequence already recorded - is refused before it is written, so the log cannot be made to agree with a rewrite by
appending to it.

## Checking a chain against its witnesses

`AuditAnchorKeeper.verify` walks the tenant's chain up to the newest anchor and compares the two readings of the
same sequence. Three answers matter:

| Verdict | Meaning | What to do |
|---|---|---|
| intact | The chain hashes to the anchored value at the anchored sequence | Nothing. Rows after the anchor are the next witness's business |
| rewritten | The chain verifies link by link but hashes differently at the anchored sequence | Treat as a tampering incident: preserve the database file and the anchor file before anything else runs |
| removed | The chain now ends *before* the anchored sequence | Same incident, different shape: rows were deleted and the head moved back |

A fourth answer is not a verdict but a state: **no anchor has been published for this tenant**. That is a tenant
whose chain has never been witnessed - a fresh installation, or a deployment with the directory unset. It is not
evidence of tampering, and it is not evidence of integrity either.

## When the scheduler refuses

The scheduler logs, per tenant, `audit anchor for tenant <id> was not published: ...` and continues with the
rest. A refusal is a finding, not a retry:

- `the chain is shorter than it was` - the head sits behind the last witness. Do not delete or rotate the anchor
  file; that file is now the only record of what the chain used to contain.
- `refusing to anchor ... with a different hash` - the sequence already has a witness and the chain now hashes
  differently at it. Same incident as `rewritten` above.

Deleting the anchor directory to "clear the error" destroys the only outside evidence and converts an incident
into an unexplained gap. Restore from backup instead, or move the directory aside and record why in the change
log.

## Boundaries

- A host-level compromise reaches both surfaces. This is a defence against a database-only rewrite, not against
  an attacker with root on the machine that runs the control plane.
- Anchors are per tenant and per sequence; they do not cover the time between two passes. A row appended and
  rewritten inside one interval leaves no witness of the original value.
- The anchor files are not included in the backup/restore drill's scope yet; `backup-restore.md` covers the
  database. Copy the directory with the backup once anchoring is enabled - a restore that brings back the rows
  but loses the last witness cannot be verified against anything.
- Off-host shipping (object storage, a remote collector, a write-once volume) is deployment work, not a shipped
  adapter. The port (`AuditAnchorSink`) is where such a sink would attach.
