# Roadmap

LightningPom is a self-hosted operations platform: a Java control plane, a node agent, an independent build runner and a React console. This page describes the current public feature boundary and the next priorities; it is not an internal delivery ledger.

## Current capabilities

The HTTP surface has 358 controller entries, plus the logout route handled by Spring Security. The Chinese and English contracts are in [API.md](API.md) and [API.en.md](API.en.md).

| Area | Current state |
|---|---|
| Control plane and agent sessions | Delivered: enrollment, authenticated WebSocket sessions, heartbeats, commands, file transfer and remote operations |
| Identity and access | Delivered: tenants, members, roles, deny-by-default authorization, MFA/TOTP, OIDC, invitations and session revocation |
| Assets and terminals | Delivered: SSH assets, host-key pinning, browser terminal, file browsing/editing, permissions and archive operations |
| Docker and Swarm | Delivered: container and image reads/lifecycle, logs, interactive exec, private registries, Swarm services and cluster operations |
| Builds and repositories | Delivered: Git/SVN repositories, build configurations, container builds, logs, webhooks, schedules and artifact collection |
| Release and distribution | Delivered: multi-target batches, per-target steps, cancellation, history and file-level rollback |
| Pipelines | Delivered through phase-three 3E.3: persistent orchestration, triggers, approvals, fan-out, multi-upstream release, tenant-local and shared portable templates, DAG execution, sub-pipelines, same/cross-tenant chains, ANY/QUORUM short-circuiting, matrices/dynamic fan-out, controlled loops, BRANCH quorum votes, manual stage/instance retry, visual graph editing, revision diff/restore, JSON/YAML exchange, live run graphs, unified admission queues, resource locks, tenant/global quotas and platform queue administration. |
| AI, MCP and knowledge base | Delivered in 0.3.0: a platform AI provider catalogue with per-tenant credentials and model selection, OpenAI-compatible streaming chat and embeddings, an outbound model allowlist and audit accounting; an MCP server with read/write/destructive tools, client registration and revocation, a stdio bridge and tenant+client-bound sessions; a pgvector-backed knowledge base with vector, full-text and hybrid retrieval. |
| Services and monitoring | Delivered: supervised services, health probes, metrics history, alerts, notification channels (including Feishu bots), multi-type monitor items with check history, IP geo resolution for audit source addresses and audit-chain integrity |
| System operations | Delivered: backup/restore, certificates, system settings, signed self-upgrade and rollback |

The data layer supports SQLite in standalone mode and MySQL or PostgreSQL (with pgvector) in cluster mode, with vendor-branched Flyway migrations and dialect gates.

## Explicit boundaries

- No compatibility layer for legacy protocols, REST paths, databases, accounts or agent keys.
- No legacy data import or in-place migration tool.
- PostgreSQL deployments are fresh-deploy only. Its migration tree is a terminal-state baseline plus the PostgreSQL
  increments written since; there is no in-place upgrade path equivalent to the 162-step SQLite/MySQL histories, so
  an existing PostgreSQL installation is recreated from backup rather than migrated step by step.
- No project or target-group entity; distribution is based on one successful build and selected agents.
- No arbitrary cyclic graphs, cross-cluster scheduling, unbounded fan-out/loops or runtime graph mutation. Phase three permits a bounded, static acyclic stage graph, conditions/joins, matrices, controlled loops, sub-pipelines and same-tenant chains. Cross-tenant chains and portable template sharing require explicit, revocable, scoped, bidirectional authorization and are disabled by default.
- No Nginx management and no full parity with legacy project-level monitoring.
- No workspace-level environment-variable scope, “remember me”, token refresh or outbound invitation email.

These are product decisions, not missing implementations. Changes to them require a separate design and compatibility review.

## Next priorities

1. **Real-engine CI coverage** — MySQL 26, PostgreSQL 17+pgvector, headless Chrome (all four console e2e suites, including a terminal over SSH), Docker and SVN run through `tools/real-engines.sh` / `.github/workflows/real-engines.yml` on the push path; `.github/workflows/postgresql.yml` keeps the weekly PostgreSQL rerun. Remaining: a hosted Nacos service container.
2. **Release and supply-chain hardening** — signed release assets and checksums. Dependency scanning (CVSS >= 7 push gate), secret scanning and reproducible package verification are already gated; see [QUALITY-BASELINE.md](QUALITY-BASELINE.md).
3. **Operational hardening** — backup/restore drills, upgrade drills, deployment templates and production configuration guidance.
4. **Adoption and documentation** — quick-start examples, screenshots, deployment recipes and contributor walkthroughs.
5. **Declarative pipeline orchestration (phase three)** — 3A through 3E.3 are delivered, including cross-tenant grants/templates, unified admission, quotas, audit, operational metrics and local capacity/SLO probes. Remaining work is production deployment-drill and live-traffic SLO evidence; planned routes do not enter the machine-readable contract baseline until implemented.

## Release policy

- `v0.0.x` versions are pre-release and unsupported.
- `v0.1.0` is the first public release line.
- HTTP, WebSocket, migration and permission changes must update both API contracts and the machine-readable contract baseline in the same change.
