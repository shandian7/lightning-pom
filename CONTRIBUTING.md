# Contributing to LightningPom

Thanks for your interest in contributing. This document explains how to build, test and
submit changes without breaking the gates.

## Prerequisites

- **JDK 25** — the root POM's enforcer pins `[25,26)`. Set `JAVA_HOME` to a JDK 25.
- **Maven 3.9+** — use the bundled wrapper `./mvnw` (Maven 3.9.16). The wrapper does not
  select a JDK.
- **Node 22** and **pnpm 12.21.0** for the console (`ui/`).
- **Gitleaks 8.30.1** for the secret scan and pre-push hook.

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
```

### What each gate does and does not prove

| Gate | Command | Covers | Does not prove |
|---|---|---|---|
| standalone | `mvn -B -ntp clean verify` | All module unit/integration tests, architecture and inventory gates, wire contracts, migration parity, coverage, `next-dist` packaging; SQLite by default | Real InnoDB, real browser, real Docker/SVN engines; coverage green ≠ correct behaviour |
| cluster | `mvn -B -ntp -Pcluster clean verify` | MySQL/PostgreSQL-dialect migrations, `next-cloud-alibaba` compilation, cluster wiring | Real MySQL or PostgreSQL (conditional cases skip without a server), live Nacos |
| console | `pnpm test:coverage && pnpm check && pnpm typecheck && pnpm build` | vitest coverage, Biome lint/format, `tsc` types, production build | Real browser behaviour (vitest uses jsdom mocks), backend integration |
| real engines | `bash tools/real-engines.sh {mysql,postgres,browser,docker,svn,nacos}` | InnoDB, PostgreSQL/pgvector, a live Docker daemon, a real `svnserve`, real browser and live Nacos cases that the default gate skips visibly | Nacos without an operator-owned namespace; engine behaviour not selected by the command you ran |
| security | `mvn -Pdependency-check verify -DfailBuildOnCVSS=7` in both push pipelines | Known CVEs in dependencies | Runtime exploitability, business-logic flaws |
| secrets | `bash tools/install-gitleaks.sh && node tools/gitleaks-scan.mjs` | Full-history and tracked-tree scans with SHA-256-pinned test-only exceptions | Secrets introduced outside git (environment variables, runtime files) |
| windows | `.github/workflows/windows.yml` (`windows-latest`) | Agent runtime branches for path handling, process launching and upgrades | Windows installer/service-manager behaviour on a real host |
| soak | `node tools/soak-test.mjs --login ... --duration 300` | Sustained signed-in reads, session store and latency/error drift | Peak throughput, multi-hour soak or production-sized data |

A green gate only proves the surface it covers. Read the "does not prove" column before
claiming a change is safe.

## Rules that will bite you

- **Frontend assets are committed in pairs.** After changing `ui/src`, run `pnpm build`;
  otherwise `UiSlotFreshnessTest` fails. The built assets live in
  `next-control-plane/src/main/resources/static/`.
- **Public documentation is intentionally small.** Keep API contracts, the roadmap,
  quality baseline and user-facing runbooks under `docs/`; do not add internal handoff
  ledgers, delivery archives or local environment notes.
- **Contract changes are enforced by tests.** Update `docs/API.md`, `docs/API.en.md`,
  the generated frontend contract and `next-archtests/contract-baseline.tsv` in the same
  change. Route, field, migration and vocabulary inventories must stay in sync.
- **Do not weaken a gate to make it pass.** If a gate is wrong, change the gate and say so
  in the pull request.

## Secrets

Test-only keys and fake secrets live in a few test fixtures. Each approved finding is
pinned by SHA-256 and its exact file/rule/line in `tools/gitleaks-test-secrets.sha256`;
do not add real credentials or broaden an entry. Run `node tools/gitleaks-scan.mjs` for
the full history, or `node tools/gitleaks-scan.mjs --no-git` for the tracked working tree.
Install the pre-push hook with `bash tools/install-hooks.sh`.

## Pull requests

- Keep changes focused; one concern per pull request.
- Describe what changed, why, and which gate you ran.
- Update `docs/API.md` / `docs/API.en.md` when you change the HTTP surface, and
  `CHANGELOG.md` for user-visible changes.
- By contributing you agree to the [Code of Conduct](CODE_OF_CONDUCT.md) and to license
  your contribution under the Apache License, Version 2.0.
