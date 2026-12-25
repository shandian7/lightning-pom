# 0012: Apache-2.0 headers and license inventory

- **Status:** Accepted

## Context

LightningPom is distributed under Apache License 2.0. Source files and generated artifacts
need an unambiguous per-file license declaration, while binaries, committed build output,
immutable migrations and third-party material must not be edited merely to satisfy a
scanner.

## Decision

- Java sources carry the standard Apache-2.0 header injected and checked by Spotless.
- Other first-party source formats carry a short `Copyright 2026 LightningPom contributors`
  plus `SPDX-License-Identifier: Apache-2.0` header inserted after any shebang or XML
  declaration (and before a script's executable body).
- `tools/license-lint.mjs` checks tracked files for a recognized header or a documented
  metadata exemption in `REUSE.toml`. JSON, lockfiles, binaries, committed console build
  output, generated artifacts, immutable Flyway migrations and bundled third-party
  notices are covered by metadata or explicitly excluded with a reason.
- The license gate runs in both delivery pipelines and locally without external
  dependencies.

## Consequences

- Shell wrappers keep their shebang on line 1; generated static assets remain byte-built
  from source.
- Adding a new text format requires a comment style in the lint tool, an exemption entry,
  or both.
- License headers are stripped before source-size and controller-size line counting so
  ratchets measure code, not boilerplate.
