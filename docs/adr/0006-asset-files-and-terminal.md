# 0006: Asset file manager and browser terminal trust rules

- **Status:** Accepted

## Context

SSH assets can expose file browsing, editing, archives and an interactive terminal. A
connection that has never verified the host key could disclose stored credentials or
file contents to an impostor. Long-lived terminal and file sessions also need limits and
audit evidence without logging sensitive content.

## Decision

- An asset must have a pinned host-key fingerprint before any `/files` route or terminal
  ticket is allowed. A mismatch is rejected before credentials are sent; resetting the
  fingerprint requires an explicit operator action after verification.
- File reads and writes stay inside the OS account boundary and an absolute POSIX path.
  Symlinks are not followed for reads or archives; writes use a temporary file and rename.
  Text edits carry `expectedSha256` and return `409 CONFLICT` when the file changed.
- Archives enforce size, entry-count and path-traversal limits. Compression and extraction
  report partial extraction explicitly rather than claiming atomicity.
- Terminal access uses a one-time ticket and a same-origin WebSocket, with a bounded number
  of concurrent sessions. Input and output are not written to the audit chain; open and
  close events with duration are.

## Consequences

- New file operations must reuse the path, host-key and authorization guards and write
  their own audit verb without logging file contents or credentials.
- Operators must probe and verify a host before using file or terminal features.
- Archive and upload size limits are part of the API contract and tested at the boundary.
