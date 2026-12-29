# 0013: Standalone orchestration and single-host footprint

- **Status:** Accepted

## Context

The standalone delivery runs eight Spring Boot processes against one SQLite file. That split is
deliberate: each service owns its schema slice and failure domain, and the internal routes between
them are authenticated by the shared internal token. Starting the stack by hand means eight
terminals, a fixed startup order (identity first for the bootstrap administrator; the gateway
before pipeline-build, which registers its stage callbacks at boot), readiness polling and a
graceful stop for each process.

An all-in-one jar would make single-host evaluation lighter, but merging eight application
contexts changes the failure boundaries, the internal-token surface and the per-service migration
ownership. It is not a packaging-only change.

## Decision

- Keep the eight-process runtime for the standalone delivery. Do not add an all-in-one artifact.
- Provide `tools/standalone-up.sh` as the local evaluation entry point:
  - `up [--no-build]` builds the eight executable jars when missing, starts identity-access,
    waits for readiness, starts access-gateway, waits for readiness, then starts the remaining six
    services in parallel and waits for each readiness probe;
  - shared state lives under `work/standalone/` (`STANDALONE_HOME` overrides it): one SQLite
    database, one generated internal token, one shared asset-credential key, backups and spool;
  - each process writes its console output and rolling log under `work/standalone/logs/`;
  - `down` sends SIGTERM in reverse order and waits up to 35 seconds before SIGKILL, matching the
    services' graceful-shutdown window; `status` reports pid and readiness; `logs [service]`
    follows one service or all of them.
- Publish the minimum single-host sizing derived from the shipped limits:
  - eight control-plane JVMs at 1 GiB each (8 GiB) and 1 vCPU each, as declared by `compose.yaml`;
  - optional agent and runner at 512 MiB each;
  - cluster shapes add 1 GiB for MySQL or PostgreSQL;
  - recommend 4 vCPU and 12 GiB RAM for a standalone control plane with headroom, and state that
    these are sizing floors, not throughput promises (see `capacity-planning.md`).

## Consequences

- Local evaluation needs one command, and the startup order is encoded in the script instead of
  living only in prose.
- The script is not a production supervisor: production continues to use the `next-dist` systemd
  units or `compose-cluster.yaml`. State under `work/standalone/` is disposable and ignored by git.
- A future all-in-one artifact would require its own design review covering context isolation,
  security filters and migrations; this ADR only settles the current packaging question.
