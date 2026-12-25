# 0003: MFA, OIDC and invitation-only enrollment

- **Status:** Accepted

## Context

Accounts are global while tenant membership and roles are scoped to a tenant. Password
changes and administrator resets must invalidate stale sessions, and external identity
providers need a binding path that cannot silently attach a privileged account to the
wrong subject.

The product intentionally does not include "remember me", token refresh or outbound
invitation email. Invitations are delivered by the inviter.

## Decision

- TOTP MFA is opt-in per account and disabled by default. A deployment can require MFA for
  OWNER/OPERATOR with `LIGHTNINGPOM_MFA_ENFORCE_REQUIRED_ROLES=true`. Enrolling or logging
  in with an enrolled account requires `LIGHTNINGPOM_MFA_KEY`; when it is missing the
  answer is `503 MFA_UNAVAILABLE` (fail closed).
- Changing a password ends every other session of that account in the same transaction but
  keeps the browser that changed it. An administrator reset, disable or role-affecting
  membership change ends the affected sessions so the next request is rejected.
- OIDC login is available when configured. Privileged accounts use the explicit bind route
  `POST /api/v1/me/oidc-bind`; callback state is tied to the current session and mismatched
  sessions write nothing. Unbinding is an OWNER action and ends the account's sessions.
- Invitation-only enrollment uses a single-use invitation token; no invitation email is
  sent by the server.

## Consequences

- Session rows are part of the security model, and role or status changes must remove them
  in the same write path.
- MFA secret material is never returned after enrollment and requires an external key.
- Deployments that enable OIDC must configure redirect and provider settings; missing
  configuration is reported as unavailable rather than falling back to an insecure mode.
