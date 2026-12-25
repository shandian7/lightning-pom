# 0002: Same-origin sessions, CSRF protection and logout

- **Status:** Accepted

## Context

The console is served from the control plane's own static slot. Session cookies therefore
stay same-origin, and browser clients need a predictable way to obtain a CSRF token before
any state-changing request, including sign-in.

Logout is registered by Spring Security rather than by a controller. The console does not
navigate to a server-rendered redirect page; it expects to stay in control of the screen.

## Decision

- No CORS configuration is shipped. Cross-origin deployment requires a separate design and
  security review; the default contract is same-origin.
- The session is carried by the container session cookie with `SameSite=lax`. The response
  to `GET /api/v1/csrf` returns `token`, `headerName` and `parameterName`; callers fetch it
  first and send the token on every write request.
- `POST /api/v1/logout` is handled by Spring Security and returns `204` with no body. It
  is not part of the controller route inventory. A rejected logout (for example a missing
  CSRF token) is a `403`, not a successful sign-out, and the console keeps the signed-in
  state visible.
- Authentication and CSRF failures use the same JSON error shape as controller errors
  (ADR 0001). Unknown `/api/` paths return `404` with `UNKNOWN_PATH`; non-API paths keep the
  SPA fallback.

## Consequences

- The security chain owns its error responses and is tested alongside controller errors.
- Adding cross-origin support means revisiting cookie, CSRF and redirect assumptions
  together.
- API documentation lists logout even though route-count inventories derive their count
  from controller mappings.
