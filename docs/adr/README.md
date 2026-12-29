# Architecture decision records

This directory records the product and engineering decisions that shape LightningPom's
public contract. Each record states the decision, its rationale and the invariants that
tests and inventories enforce. Code comments summarize the local rule and link here when
the broader context matters.

| ADR | Topic |
|---|---|
| [0001](0001-machine-readable-errors-and-bilingual-ui.md) | Machine-readable error codes and bilingual console |
| [0002](0002-csrf-session-and-logout.md) | Same-origin sessions, CSRF protection and logout |
| [0003](0003-mfa-oidc-and-invitations.md) | MFA, OIDC and invitation-only enrollment |
| [0004](0004-postgresql-fresh-deploy.md) | PostgreSQL fresh-deploy migrations and parity exemptions |
| [0005](0005-pipeline-boundaries.md) | Bounded pipeline graphs and tenant boundaries |
| [0006](0006-asset-files-and-terminal.md) | Asset file manager and browser terminal trust rules |
| [0007](0007-ai-mcp-knowledge-boundaries.md) | AI, MCP and knowledge-base boundaries |
| [0008](0008-quality-gates-and-baselines.md) | Quality gates, inventories and shrink-only baselines |
| [0009](0009-agent-upgrade-and-version-pointer.md) | Signed upgrades and text version pointers |
| [0010](0010-audit-targets-and-tamper-evidence.md) | Audit targets, own-trail scope and tamper evidence |
| [0011](0011-sqlite-single-writer-and-wal.md) | SQLite single-writer mode and WAL settings |
| [0012](0012-license-headers-and-reuse.md) | Apache-2.0 headers and license inventory |
| [0013](0013-standalone-orchestration-and-footprint.md) | Standalone orchestration and single-host footprint |
| [0014](0014-signed-internal-service-tokens.md) | Signed short-lived tokens for internal service calls |

New decisions should use the next four-digit number and keep the same four sections:
Status, Context, Decision, Consequences.
