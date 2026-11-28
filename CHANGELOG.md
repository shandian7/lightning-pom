# Changelog

All notable user-visible changes to LightningPom are documented here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/); versions follow
[Semantic Versioning](https://semver.org/).

## [Unreleased]

### Added

- Phase-three 3D pipeline workbench: SVG graph editing with drag/connect,
  auto-layout, zoom/minimap, multi-select copy/paste and undo/redo; node
  inspection and graph validation; revision diff/restore; template subgraph
  insertion; JSON/YAML import/export; and a live run graph with attempts,
  instances, critical path, blocking reasons, outputs, logs and artifacts.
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
