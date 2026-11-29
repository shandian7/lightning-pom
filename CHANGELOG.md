# Changelog

All notable user-visible changes to LightningPom are documented here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/); versions follow
[Semantic Versioning](https://semver.org/).

## [Unreleased]

## [0.2.1] - 2026-11-30

### Added

- Pipeline capability pack close-out: per-key run slots and a tenant-wide run page in the
  JDBC pipeline store, per-chain event pages, and a MySQL `SKIP LOCKED` claim path.
- Resource-style pipeline trigger routes: `POST /api/v1/pipelines/{id}/triggers` creation,
  optimistic-locked `PATCH` and `DELETE /api/v1/pipeline-triggers/{triggerId}`; the action and
  menu catalogs cover the new capability menus (V138-V141, dual dialect).
- Console: cross-tenant chain grants screen, counterparty and recent-event views, and
  run-graph lineage; idempotent v1 run replay semantics are documented (same key returns the
  original run, no parameter comparison).
- Gate coverage for the new store paths on SQLite plus route, replay, migration,
  port-wiring and row-scope inventory entries.

### Changed

- Behavior-preserving Java 25 modernization across modules: collection access, functional
  interfaces, thread creation, exception parameters and byte encoding.

## [0.2.0] - 2026-11-29

### Added

- Phase-three 3E.2 cross-tenant pipeline template sharing: approved portable
  previews, required recipient-side resource bindings, parameter defaults and
  instantiation into an independent tenant-local definition; shared entries are
  read-only and revocation blocks only future instantiation.
- Phase-three 3E.3 enterprise admission: durable run/stage queue facts, token CAS,
  priority/tenant-weight/aging ordering, TTL and queue-depth guards, resource
  locks, tenant/definition/global quotas with MySQL current reads, manual
  admit/expire, queue/quota audit, SLO timers/probes, operational meters and a
  platform-admin console.
- Phase-three 3E.1 cross-tenant pipeline grants: INBOUND applications, counterparty
  approval into an OUTBOUND mirror under the same grant id, revocation on either
  side disabling both, OWNER-only `MANAGE_PIPELINE_GRANTS`, granted cross-tenant
  chain edges re-validated on both sides at dispatch with GRANT_REQUIRED and
  GRANT_EXPIRED skip reasons, and dual-tenant audit with V135 verbs.
- Phase-three 3D pipeline workbench: SVG graph editing with drag/connect,
  auto-layout, zoom/minimap, multi-select copy/paste and undo/redo; node
  inspection and graph validation; revision diff/restore; template subgraph
  insertion; JSON/YAML import/export; and a live run graph with attempts,
  instances, critical path, blocking reasons, outputs, logs and artifacts.
  Edge conditions are now editable on the canvas (SUCCESS/FAILURE/PARTIAL/
  ANY_TERMINAL/ALWAYS or a boolean expression); canvas nodes carry
  orchestration badges (matrix, loops, sub-pipeline, approval, retry, join
  mode, concurrency key, condition) with a configuration summary; the stage
  inspector edits every v2 orchestration field (dependencies, conditions,
  join, retry, matrix, repeat, sub-pipeline, outputs, concurrency key);
  new definitions can opt into v2 authoring and existing drafts support a
  dry-run simulation panel; the run graph collapses matrix/loop instances,
  explains why a stage has not run, shows approval quorum and translated
  blocking reasons, and a 100-node/512-edge render budget is tested.
- Phase-three 3C advanced orchestration: ANY/QUORUM short-circuiting,
  matrices/dynamic fan-out, FOR_EACH/WHILE loops, BRANCH quorum votes,
  instance-aware run details and idempotent manual stage/instance retry.
- Phase-three 3B.2 same-tenant pipeline chains: validated chain configuration,
  durable terminal-run outbox, idempotent dispatch, SKIP/QUEUE handling, lineage
  and TTL guards, chain-event history in the console, and audit/metrics support.

### Changed

- MFA is now optional by default. Only accounts that explicitly enable and confirm an
  authenticator are challenged at sign-in; role-based enrollment remains available as an
  explicit deployment policy.

## [0.1.0] - 2026-11-24

### Added

- First open-source release: control plane, agent, runner and console under the Apache
  License, Version 2.0.
- Standalone (SQLite) and cluster (MySQL, optional Nacos) delivery profiles.
- Console shipped as built assets inside the executable jar.

### Fixed

- Light-theme informational text now meets WCAG AA contrast.
- Public documentation is limited to API contracts, the roadmap, quality baseline and user-facing runbooks.
- Secret scanning now pins test-only exceptions by SHA-256 and exact finding location.

### Notes

- `v0.0.x` tags are pre-release and are not supported.
