# 0001: Machine-readable error codes and bilingual console

- **Status:** Accepted

## Context

The HTTP error body carries a human-readable English sentence (`error`) and a stable
machine-readable identifier (`code`). The console is bilingual, while the API sentence
may cover several causes (for example, one sign-in failure message intentionally avoids
revealing whether a user, password or membership was wrong).

The console must branch on semantics without parsing prose, and switching language must
not change the underlying contract. A status code alone is not enough because one status
can have several operator-facing explanations.

## Decision

- Every handler that decides an HTTP status also emits the matching `code`; status codes
  keep their existing semantics and are the fallback when a `code` is absent.
- The `error` sentence stays English and is not translated server-side. The console selects
  its own localized explanation from `code`; unknown codes fall back to a status-based
  sentence and never parse the text.
- Error codes use the shared `ErrorCode` / `ErrorView` vocabulary. Protocol rejections
  carried from a machine reuse their protocol code instead of inventing parallel labels.
- The console may react to a code with navigation (for example forcing password rotation
  for `PASSWORD_CHANGE_REQUIRED`), while other codes such as `FORBIDDEN` leave the current
  screen in place.

## Consequences

- New refusal paths must supply a code and a test; adding only a status or a sentence fails
  the error-carrier inventories.
- Bilingual content belongs in the console catalog. API tests assert stable codes and
  statuses, not translated prose.
- `docs/API.md` and `docs/API.en.md` document the code table and the fallback rule.
