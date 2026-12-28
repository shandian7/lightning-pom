# ADR 0014: Signed short-lived tokens for internal service calls

## Status

Accepted (2026-12-28).

## Context

The eight control-plane services call each other on `/internal/**`. Today every call carries one shared
static secret in `X-LightningPom-Service-Token`: a header captured from a log or a misbehaving peer stays
usable until the deployment rotates the key, it says nothing about which service sent it, and it is valid
for every internal route on every owning service. The token already has a cluster fail-fast guard
(`ClusterInternalTokenGuard`) and a dual-key rotation window (`previous-token`); both are kept.

The trust model also has three gaps beyond the static secret: the raw `java.net.http` calls used for
internal SSE streams and the interactive Docker exec WebSocket did not attach the token at all, the
internal door had no per-caller ceiling, and internal-call rejections were counted only as one opaque
`rejected` counter.

## Decision

Every outbound internal call carries a short-lived HMAC-SHA256 signed token in the existing header:

```
v1.<base64url(payload)>.<base64url(hmac)>
payload = iss \n aud \n scope \n iat \n exp
```

- **Claims**: `iss` is the calling service (`spring.application.name`, canonicalised without the
  `lightningpom-` prefix), `aud` is the owning service (resolved from the target URL against the
  `lightningpom.remote.*.url` properties and the loopback defaults), `scope` is the exact request
  `METHOD /path`, and `iat`/`exp` bound the token to a two-minute lifetime (five minutes maximum accepted).
- **Signing key**: `lightningpom.internal.token` signs outbound calls; the server accepts the current and
  previous key during a rotation. `signed-only` (default false; `compose-cluster.yaml` defaults it true once
  every peer is on this version) refuses the legacy static token. `peer-tokens` (`name=secret,...`)
  optionally gives each caller its own signing key; when the map is non-empty, the server looks the key up
  by the token's issuer so one compromised caller cannot mint another caller's identity.
- **Transport coverage**: the shared `RestClient.Builder` stamps signed tokens for every ordinary internal
  call, and the raw SSE/WebSocket transport (`RemoteDockerStreaming`) signs its request and handshake with
  the same clock, audience and scope rules.
- **Timeouts**: internal `RestClient` builders get bounded connect/read timeouts
  (`connect-timeout-millis` default 5000, `request-timeout-millis` default 300000, both tunable) so a dead
  peer fails as a refusal instead of parking the caller.
- **Rate limiting and audit**: the door caps each authenticated caller per minute
  (`rate-limit-per-minute`, default 12000, 0 disables) and answers an over-limit caller with HTTP 429
  `{"error":..., "code":"RATE_LIMITED"}` through the shared error contract. Accepted requests carry the
  verified caller on the request attribute `lightningpom.internal.caller`; refusals log the stable reason
  and request line without any token or secret; `lightningpom.internal.rate_limited` is published beside
  `lightningpom.internal.calls`.
- **Audience resolution**: `InternalServiceAudiences` normalises loopback spellings (`localhost`,
  `127.0.0.1`, `::1`) and WebSocket schemes (`ws`/`wss` as `http`/`https`), and registers both the
  configured peer URL and its loopback default so a callback URL and a Compose service name resolve to the
  same logical service. An unknown target falls back to the legacy static token unless `signed-only` is on,
  in which case the call fails closed.
- **Configuration home**: `InternalServiceSecurityConfiguration` auto-configures the outbound signer and
  the inbound filter from the same `Environment` properties; the eight security configurations inject the
  filter bean instead of rebuilding it.

## Consequences

- A captured signed token is valid for at most two minutes, only for the owning service and only for the
  exact method+path that was signed; it cannot be replayed against another internal route or service.
- Rolling upgrades remain safe: until `signed-only` is enabled, the server accepts both signed and legacy
  static tokens; once enabled, a peer that still sends the legacy token is refused visibly with reason
  `signed_required`.
- The shared deployment key still means any service holding it can forge another caller's `iss` when
  `peer-tokens` is empty. Deployments that need per-caller isolation configure `peer-tokens` (and each
  service's own `token` becomes its credential); mTLS remains the next step when the network provides it.
- The clock is the deployment's wall clock within a 30-second skew allowance; a severely skewed peer fails
  with `NOT_YET_VALID`/`EXPIRED`, both visible on the internal-call counter and structured log line.
- Existing deployments and test harnesses that only configure a token keep working: blank token still
  leaves the standalone door open, and raw tokens are still accepted while `signed-only` is false.
