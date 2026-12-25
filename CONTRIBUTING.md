# Contributing to LightningPom

Thanks for your interest in contributing. This document explains how to build, test and
submit changes without breaking the gates.

## Prerequisites

- **JDK 25** — the root POM's enforcer pins `[25,26)`. Set `JAVA_HOME` to a JDK 25.
- **Maven 3.9+** — use the bundled wrapper `./mvnw` (Maven 3.9.16). The wrapper does not
  select a JDK.
- **Node 22 LTS** (`ui/package.json` declares `engines.node >= 20.19`) and **pnpm 12.21.0** for the console
  (`ui/`). CI pins Node 22 and pnpm 12.21.0; the current checkout has also been verified locally on Node
  26.15.0.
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
  `next-access-gateway/src/main/resources/static/`.
- **Public documentation is intentionally small.** Keep API contracts, the roadmap,
  quality baseline and user-facing runbooks under `docs/`; do not add internal handoff
  ledgers, delivery archives or local environment notes.
- **Contract changes are enforced by tests.** Update `docs/API.md`, `docs/API.en.md`,
  the generated frontend contract and `next-archtests/contract-baseline.tsv` in the same
  change. Route, field, migration and vocabulary inventories must stay in sync.
  The one-command refresh is `bash tools/regen-contract.sh` (regenerate the contract, refresh
  the baseline, rebuild the UI slot); review the diff and append the new baseline digest to the
  breaking-change section of both API documents when it moved.
- **Console/contract sync checklist** (for any change under `ui/src` or a controller record/route):
  - [ ] `bash tools/regen-contract.sh` (or regenerate the contract, then `pnpm build` in `ui/`)
  - [ ] `docs/API.md` and `docs/API.en.md` updated for response/route changes
  - [ ] `next-archtests/contract-baseline.tsv` + `.sha256` regenerated via `bash tools/contract-baseline.sh`
        and the digest line added to both API documents
  - [ ] `cd ui && pnpm check && pnpm test:coverage && pnpm typecheck && pnpm build` passes
  - [ ] the rebuilt `next-access-gateway/src/main/resources/static/` slot and `ui-src.stamp` are committed
- **Migrations are authored for all three dialects.** SQLite and MySQL must add the same versioned
  file; PostgreSQL must receive the equivalent change in its baseline/incremental set or an explicit
  parity note. New columns must state nullability and defaults that are compatible across SQLite,
  MySQL and PostgreSQL, and must not add a dialect-only index or constraint outside the registered
  exceptions in `docs/QUALITY-BASELINE.md`. Regenerate/add the migration parity fixtures together
  with the migration.
- **Static-analysis baselines only shrink.** `RecordShapeInventoryTest`, `ControllerSizeInventoryTest`,
  `SourceSizeInventoryTest` and `EmptyCatchInventoryTest` record current wide records, oversized
  controllers, main-source files above 400 lines and empty catch blocks. `PmdInventoryTest` ratchets
  the PMD reports produced by `tools/pmd/lightningpom-ruleset.xml` (`pmd-baseline.tsv`),
  `SpotBugsInventoryTest` ratchets the Low-priority SpotBugs reports filtered by
  `tools/spotbugs/lightningpom-exclude.xml` (`spotbugs-baseline.tsv`), and main
  compilation enforces the curated Error Prone checks. Split the code first, then
  regenerate a baseline with its write flag; never raise a count or leave a new `next-*` file above the
  ceiling. A SQLite/MySQL migration above V150 also needs a PostgreSQL increment naming it or a reviewed
  row in `next-archtests/postgresql-parity-exemptions.tsv`.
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
