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
| `next-protocol` | Frame and payload codec; `MsgType` is the source of truth for frame numbers |
| `next-core` | Use cases, domain model, audit, credential ring (no framework dependency) |
| `next-core-tck` | SPI technology compatibility kit |
| `next-session` | Session primitives |
| `next-credential` | Credential store |
| `next-infra-jdbc` | JDBC adapters (SQLite, MySQL and PostgreSQL dialects) |
| `next-infra-standalone` | Standalone adapters |
| `next-cloud-alibaba` | Cluster profile only: Nacos config center |
| `next-control-plane-adapters` | Control-plane adapters (SSH, Docker, alerting, crypto) |
| `next-control-plane` | Control plane (controllers, security chain, wiring) |
| `next-runner` | Build execution daemon |
| `next-agent` | Node agent |
| `next-contract-tests` | Wire contract tests |
| `next-archtests` | Architecture, documentation and inventory gates |
| `next-dist` | Distribution packaging (control plane / agent / runner tar.gz) |
| `ui` | Console frontend (React + Ant Design) |

## Requirements

- **JDK 25** — the root POM's enforcer pins `[25,26)`; the compiler uses `release=25`.
- **Maven 3.9+** — use the bundled wrapper (`./mvnw`, Maven 3.9.16). The wrapper does not
  select a JDK, so `JAVA_HOME` must point at JDK 25.
- **Node 22** and **pnpm 12.21.0** for the console (`ui/package.json` declares
  `engines.node >= 20.19`; the CI pipelines pin pnpm 12.21.0).

## Quick start (standalone, local)

Standalone mode uses SQLite and no middleware.

```bash
# 1. Backend (port 18081)
export JAVA_HOME=$(/usr/libexec/java_home -v 25)   # macOS; elsewhere point at your JDK 25
SERVER_PORT=18081 ./mvnw -B -ntp -pl next-control-plane -am -P standalone spring-boot:run
```

The bootstrap administrator is created only when the user table is empty:

```bash
LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_LOGIN=admin \
LIGHTNINGPOM_SECURITY_BOOTSTRAP_ADMIN_PASSWORD='a-long-random-password' \
  java -jar next-control-plane/target/next-control-plane-0.3.0-exec.jar --server.port=18081
```

MFA is optional by default: only accounts that enable and confirm an authenticator are
challenged at sign-in. Set `LIGHTNINGPOM_MFA_ENFORCE_REQUIRED_ROLES=true` only when
deployment policy requires OWNER/OPERATOR enrollment. The database defaults to
`lightningpom.db` in the repository root (override with `LIGHTNINGPOM_DB`); the first
standalone start also generates `asset-credential.key` (mode 0600) next to it.

```bash
# 2. Console (Vite dev server, port 5173, proxies /api to 18081)
cd ui
pnpm install
pnpm dev
```

Open <http://127.0.0.1:5173> and sign in as `admin`.

## Quick start (Docker)

The image compiles the control plane from source and serves the committed console assets.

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

To report a vulnerability, follow [SECURITY.md](SECURITY.md). Do not open a public issue
for security reports.

## License

Distributed under the [Apache License, Version 2.0](LICENSE). Third-party notices are in
[THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md).
