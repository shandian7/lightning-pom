# 0009: Signed upgrades and text version pointers

- **Status:** Accepted

## Context

The platform and its agents upgrade themselves from signed packages. Installations need a
single, inspectable notion of the active release, a safe restart handoff, and a rollback
path when the new process does not confirm health.

## Decision

- Release packages are verified by SHA-256 and an Ed25519 signature before unpacking.
  The deployment supplies a trusted public key; packages from any other key are refused.
- The active release is a text pointer named `current` containing a version. POSIX
  launchers follow it with a symlink; Windows service launchers read the same text file
  through `run-current.cmd`. Agent and runner self-upgrades use their own detached helper
  and junction/symlink layout.
- The upgrade executor applies a backup precondition, swaps the pointer, requests a restart
  through the configured command or packaged restart script, and waits for the new process
  to write `run/upgrade-result.json` during a health window. Failure before confirmation
  rolls back the pointer and restarts the previous release.
- Agent rollouts support cohort labels and failure-rate circuit breaking. An agent refuses
  a version older than its own unless explicitly allowed on that machine.

## Consequences

- Restart wrappers are part of the delivery contract and are checked with `sh -n` and
  first-line shebang assertions.
- Operators keep previous release directories until the new version is confirmed; the
  signing key and public key rotation procedure is documented in the upgrade runbook.
- Upgrade execution never accepts an arbitrary URL or runtime-uploaded executable.
