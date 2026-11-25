# Roadmap

LightningPom is a self-hosted operations platform: a Java control plane, a node agent, an independent build runner and a React console. This page describes the current public feature boundary and the next priorities; it is not an internal delivery ledger.

## Current capabilities

The HTTP surface has 246 controller entries, plus the logout route handled by Spring Security. The Chinese and English contracts are in [API.md](API.md) and [API.en.md](API.en.md).

| Area | Current state |
|---|---|
| Control plane and agent sessions | Delivered: enrollment, authenticated WebSocket sessions, heartbeats, commands, file transfer and remote operations |
| Identity and access | Delivered: tenants, members, roles, deny-by-default authorization, MFA/TOTP, OIDC, invitations and session revocation |
| Assets and terminals | Delivered: SSH assets, host-key pinning, browser terminal, file browsing/editing, permissions and archive operations |
| Docker and Swarm | Delivered: container and image reads/lifecycle, logs, interactive exec, private registries, Swarm services and cluster operations |
| Builds and repositories | Delivered: Git/SVN repositories, build configurations, container builds, logs, webhooks, schedules and artifact collection |
| Release and distribution | Delivered: multi-target batches, per-target steps, cancellation, history and file-level rollback |
| Services and monitoring | Delivered: supervised services, health probes, metrics history, alerts, notification channels and audit-chain integrity |
| System operations | Delivered: backup/restore, certificates, system settings, signed self-upgrade and rollback |

## Explicit boundaries

- No compatibility layer for legacy protocols, REST paths, databases, accounts or agent keys.
- No legacy data import or in-place migration tool.
- No project or target-group entity; distribution is based on one successful build and selected agents.
- No cross-agent DAG scheduler or arbitrary dependency orchestration.
- No Nginx management and no full parity with legacy project-level monitoring.
- No workspace-level environment-variable scope, “remember me”, token refresh or outbound invitation email.

These are product decisions, not missing implementations. Changes to them require a separate design and compatibility review.

## Next priorities

1. **Real-engine CI coverage** — MySQL 8.4 and headless Chrome now run on every push/PR through `tools/real-engines.sh`. Remaining: a hosted Nacos service container and real-engine Docker/SVN suites.
2. **Release and supply-chain hardening** — signed release assets and checksums. Dependency scanning (CVSS >= 7 push gate), secret scanning and reproducible package verification are already gated; see [QUALITY-BASELINE.md](QUALITY-BASELINE.md).
3. **Operational hardening** — backup/restore drills, upgrade drills, deployment templates and production configuration guidance.
4. **Adoption and documentation** — quick-start examples, screenshots, deployment recipes and contributor walkthroughs.

## Release policy

- `v0.0.x` versions are pre-release and unsupported.
- `v0.1.0` is the first public release line.
- HTTP, WebSocket, migration and permission changes must update both API contracts and the machine-readable contract baseline in the same change.
