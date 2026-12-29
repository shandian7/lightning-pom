# LightningPom

[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](LICENSE)
[![JDK](https://img.shields.io/badge/JDK-25+-orange.svg)](https://java.com)
[![Node](https://img.shields.io/badge/Node-22-green.svg)](https://nodejs.org)

LightningPom is a self-hosted operations platform: a control plane (Java 25 + Spring
Boot) that collaborates with an agent on each managed machine over a single WebSocket
session, plus an independent runner for builds and a React/Ant Design console served
from the control plane itself.

> **Use it only on machines you own or are authorised to manage.** LightningPom can
> execute commands, transfer files and manage services on enrolled nodes. Deploy it
> only where you have the right to do so.

## Features

- **Control plane** — HTTP API, WebSocket session endpoint, security chain, scheduling,
  audit and alerting. Authorisation is deny-by-default at the use-case layer, scoped by
  role and tenant; every tenant gets an append-only hash-chained audit log.
- **Agent** — a daemon on the managed machine. One WebSocket session carries command
  execution, file browsing/writing, Docker operations and long-running service
  supervision. It is itself supervised by systemd or a Windows service.
- **Runner** — a separate build execution plane with its own identity, reusing the agent
  session protocol for Git/SVN checkouts and container builds.
- **Console** — React + Ant Design, served same-origin from the control plane; the built
  assets ship inside the executable jar.
- **Accounts & access** — MFA, OIDC, invite-only enrollment, role and tenant scoping.
- **AI, MCP and knowledge base** — a platform AI provider catalogue with per-tenant
  credentials and model selection, OpenAI-compatible streaming chat and embeddings, and
  an outbound model allowlist; an MCP server with read/write/destructive tools plus client
  registration and revocation; pgvector-backed vector, full-text and hybrid retrieval.
- **Operations** — scripts and command templates, online file management, Docker/Swarm,
  online builds, signed agent self-upgrade, distribution release and rollback, alerting,
  monitoring and history, backups, certificates and upgrade pre-flight checks.

## Architecture

<p align="center">
  <a href="docs/architecture.html">
    <img src="docs/architecture-overview.svg" alt="LightningPom architecture overview" width="960">
  </a>
</p>

[Open the detailed interactive architecture diagram](docs/architecture.html) to copy it or export
SVG/PNG/PDF. The static SVG export remains available when the CDN-backed image exporters are offline.

## Repository layout

| Module | Responsibility |
|---|---|
| `next-common` | Wire contracts, shared value types and multi-module domain services / use-case orchestration (zero I/O, no framework dependency) |
| `next-runtime-io` | JDK-only file I/O utilities shared by the edge and services (partial transfer, content digest, installed version) |
| `next-platform-starter` | Shared runtime kernel: JDBC adapters, migrations, Flyway, observation helpers, internal-call helpers |
| `next-service-clients` | Shared HTTP client adapters for cross-service calls (no service-module dependencies) |
| `next-access-gateway` | Access gateway: machine-facing APIs, agent sessions, the execution plane, the console shell |
| `next-identity-access` | Identity and access: tenants, members, accounts, sessions, sign-in |
| `next-asset-operations` | Asset operations: Docker and Swarm, commands, files, the transfer ledger |
| `next-pipeline-build` | Pipeline build: definitions, instances, stages, templates |
| `next-aigc` | AI knowledge base: datasets, chunks, retrieval |
| `next-observability` | Observability: alerts, rules, metrics, delivery |
| `next-system-config` | System configuration: tenant variables, upgrade jobs, the release channel |
| `next-audit-service` | Audit service: the audit chain's read side |
| `next-runner` | Build execution daemon |
| `next-agent` | Node agent |
| `next-contract-tests` | Wire contract tests |
| `next-archtests` | Architecture, documentation and inventory gates |
| `next-dist` | Distribution packaging (services / agent / runner tar.gz) |
| `next-cloud-alibaba` | Cluster profile only: Nacos config center |
| `ui` | Console frontend (React + Ant Design) |

## Requirements

- **JDK 25** — the root POM's enforcer pins `[25,26)`; the compiler uses `release=25`.
- **Maven 3.9+** — use the bundled wrapper (`./mvnw`, Maven 3.9.16). The wrapper does not
  select a JDK, so `JAVA_HOME` must point at JDK 25.
- **Node 22 LTS** and **pnpm 12.21.0** for the console (`ui/package.json` declares
  `engines.node >= 20.19`; CI pins Node 22 and pnpm 12.21.0; current local verification
  also passed on Node 26.15.0).

## Quick start (standalone, local)

Standalone mode uses SQLite and no middleware. The control plane runs as eight Spring Boot
services, each its own process on its own port, plus the agent and the build runner. Every service
shares the same SQLite database (`lightningpom.db`, override with `LIGHTNINGPOM_DB`), the same
`asset-credential.key`, and the same `LIGHTNINGPOM_INTERNAL_TOKEN` for internal doors (blank is
acceptable on one trusted box, but all processes must agree).

| Service | Port | Role |
|---|---|---|
| `next-access-gateway` | 18081 | Front door: console shell, routes, agent WSS sessions |
| `next-identity-access` | 18082 | Tenants, accounts, sign-in, bootstrap admin, sessions |
| `next-asset-operations` | 18083 | Docker/Swarm, commands, files, transfers |
| `next-pipeline-build` | 18084 | Definitions, runs, templates, real engines |
| `next-aigc` | 18085 | AI providers, MCP, knowledge base |
| `next-observability` | 18086 | Alerts, rules, metrics, delivery |
| `next-system-config` | 18087 | Tenant variables, upgrades, release channel |
| `next-audit-service` | 18088 | Audit chain read side |

**Startup order (local processes)**

1. Start `identity-access` first: it creates the bootstrap administrator only while the user
   table is empty and owns the sign-in API the console needs.
2. Start the remaining seven services (they can start in parallel; the gateway forwards to each
   via its route table). `access-gateway` on 18081 is the only port the console talks to.
3. Start `agent` and `runner` when you need managed nodes or builds; both connect outbound over
   WSS and need no inbound port.
4. Start the console last: `cd ui && pnpm install && pnpm dev` (Vite on 5173). Its `/api` and
   `/actuator` proxy targets `LIGHTNINGPOM_BACKEND`, defaulting to
   `http://127.0.0.1:18081` (the gateway) - do not point it at a single business service.

For local evaluation, `tools/standalone-up.sh` runs the whole standalone control plane in one
command (builds missing jars, starts identity then the gateway then the remaining six, waits for
readiness, and keeps state/logs under `work/standalone/`):

```bash
bash tools/standalone-up.sh up      # http://127.0.0.1:18081, admin / admin1234567 (rotate on first sign-in)
bash tools/standalone-up.sh status
bash tools/standalone-up.sh down
```

See [deployment.md](docs/runbooks/deployment.md) §3.1 and [ADR 0013](docs/adr/0013-standalone-orchestration-and-footprint.md)
for the startup order and the minimum single-host footprint.

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 25)   # macOS; elsewhere point at your JDK 25

# 1. Identity first (bootstrap admin created on an empty user table)
SERVER_PORT=18082 ./mvnw -B -ntp -pl next-identity-access -am -P standalone spring-boot:run
# or from the packaged jar:
LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_LOGIN=admin \
LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_PASSWORD='a-long-random-password' \
  java -jar next-identity-access/target/next-identity-access-2.0.0-exec.jar --server.port=18082

# 2. Access gateway and the other six services (one process per module)
SERVER_PORT=18081 ./mvnw -B -ntp -pl next-access-gateway -am -P standalone spring-boot:run
# repeat for next-asset-operations (18083), next-pipeline-build (18084), next-aigc (18085),
# next-observability (18086), next-system-config (18087), next-audit-service (18088)

# 3. Console (Vite dev server, port 5173, proxies /api and /actuator to 18081)
cd ui
pnpm install
pnpm dev
```

For a same-origin build instead of the Vite dev server, run `pnpm build` in `ui/`; the output
lands in `next-access-gateway/src/main/resources/static/` and is served by the gateway at
<http://127.0.0.1:18081>. Open <http://127.0.0.1:5173> with `pnpm dev` and sign in as `admin`.

MFA is optional by default: only accounts that enable and confirm an authenticator are
challenged at sign-in. Set `LIGHTNINGPOM_MFA_ENFORCE_REQUIRED_ROLES=true` only when
deployment policy requires OWNER/OPERATOR enrollment. The first standalone start also generates
`asset-credential.key` (mode 0600) beside the database.

## Quick start (Docker)

The image compiles the control plane from source and serves the committed console assets.

> **Scope:** single-box `compose.yaml` (SQLite, single writer) is for evaluation and single-machine
> personal use only. For production, deploy the `next-dist` systemd units or the cluster Compose
> topology (`compose-cluster.yaml`, MySQL/PostgreSQL) behind a TLS reverse proxy; see
> [deployment.md](docs/runbooks/deployment.md).

```bash
cp .env.example .env     # defaults: admin / admin1234567, rotation forced on first sign-in
docker compose up -d --build
```

Open <http://127.0.0.1:18081> and sign in with `admin` / `admin1234567`. That password is
published, so the first sign-in must replace it: every other route answers
`403 PASSWORD_CHANGE_REQUIRED` until the rotate screen is done. State lives in the
`lightningpom-data` volume mounted at `/data` (SQLite database, asset key, logs, backups,
spool), so replacing the container does not lose it.

`LIGHTNINGPOM_ADMIN_PASSWORD` is read only while the user table is empty. To start with a
secret of your own instead, set it in `.env` before the first `up` and set
`LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_REQUIRE_PASSWORD_CHANGE=false`. Docker does not rebuild the console: run
`pnpm build` in `ui/` before `docker compose up --build` when its sources changed.

### Cluster compose (MySQL + optional Nacos 3.x)

Build the cluster image once, then Compose resolves the startup chain:
`mysql (healthy) → access-gateway (healthy) → identity-access → asset-operations →
pipeline-build → aigc → observability → system-config → audit-service`. Nacos 3.x serves optional
config import only (`lp-gate` namespace), never service discovery.

```bash
docker build --build-arg MAVEN_PROFILES=cluster -t lightningpom:cluster .
docker compose -f compose-cluster.yaml up -d --build
curl -i http://127.0.0.1:18081/actuator/health
```

## Build and test

```bash
# Full standalone gate (default delivery)
./mvnw -B -ntp -Pstandalone clean verify

# Cluster profile (MySQL/PostgreSQL dialect + Nacos module)
./mvnw -B -ntp -Pcluster clean verify

# Console gates
cd ui && pnpm test:coverage && pnpm check && pnpm typecheck && pnpm build

# Real-engine gates (MySQL 26 / PostgreSQL 17+pgvector / headless Chrome / live Docker and SVN / operator-owned Nacos)
bash tools/real-engines.sh mysql
bash tools/real-engines.sh postgres
bash tools/real-engines.sh browser
bash tools/real-engines.sh docker
bash tools/real-engines.sh svn
bash tools/real-engines.sh nacos

# Load/soak against a running control plane (the scheduled workflow runs five minutes)
node tools/soak-test.mjs --login admin --password '...' --duration 300 --concurrency 4
```

Windows CI runs the agent suite on `windows-latest` (`.github/workflows/windows.yml`); the weekly
soak job lives in `.github/workflows/soak.yml`.

The standalone gate covers unit and integration tests, architecture and inventory gates,
wire contract tests, migration parity, coverage gates and `next-dist` packaging. See
`CONTRIBUTING.md` for the full gate table and its limits.

## Documentation

- `docs/API.md` / `docs/API.en.md` — HTTP contract (Chinese and English).
- `docs/ROADMAP.md` — public feature boundary and next priorities.
- `docs/QUALITY-BASELINE.md` — required checks, automated contracts and known limits.
- `docs/runbooks/` — operational runbooks (deployment, backup/restore, upgrade rollback,
  capacity planning, troubleshooting, certificate rotation, system configuration, batch release).

## Contributing

Read [CONTRIBUTING.md](CONTRIBUTING.md) before opening a pull request. By participating
you agree to the [Code of Conduct](CODE_OF_CONDUCT.md).

## Security

To report a vulnerability, follow [SECURITY.md](SECURITY.md): use the Gitee (email) entry
from the primary repository or GitHub private vulnerability reporting from the mirror. Do
not open a public issue for security reports.

## License

Distributed under the [Apache License, Version 2.0](LICENSE). Third-party notices are in
[THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).
