# Changelog

All notable user-visible changes to LightningPom are documented here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/); versions follow
[Semantic Versioning](https://semver.org/).

## [Unreleased]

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
- Public documentation is limited to API contracts, the roadmap, quality baseline and user-facing runbooks.
