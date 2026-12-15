# Quality baseline

LightningPom uses deterministic local gates, architecture inventories and conditional real-engine suites. A green default gate proves the standalone/SQLite and mocked-engine surface; it does not prove live MySQL, live PostgreSQL, live Nacos, Docker, SVN or browser behaviour.

## Required checks

```bash
./mvnw -B -ntp -Pstandalone clean verify
./mvnw -B -ntp -Pcluster clean verify
(cd ui && pnpm check && pnpm test:coverage && pnpm typecheck && pnpm build && pnpm check:bundle)
bash tools/install-gitleaks.sh
node tools/gitleaks-scan.mjs
node tools/gitleaks-scan.mjs --no-git
```

The repository pre-push hook repeats the version, bundle and secret checks after `bash tools/install-hooks.sh` is run. Both delivery pipelines run the secret scan too: `tools/install-gitleaks.sh` downloads the pinned release, verifies its SHA-256 and puts it under `tools/.tools/bin`, so CI does not depend on a scanner preinstalled in the image. `pnpm check` is the frontend's whole static gate: Biome, the UX anti-pattern scan, the typography and inline-style guards, the clone ratchet, the bundle budget and the generated-contract shape.

## Automated contracts

| Surface | Guard |
|---|---|
| HTTP routes and bilingual contract | Controller inventory, route parity and response-field checks |
| WebSocket frames | Protocol codec and wire contract tests |
| Migrations and schema | SQLite/MySQL/PostgreSQL parity (PostgreSQL is fresh-deploy only: one terminal-state baseline plus increments, with no in-place history equivalent to the 162-step SQLite/MySQL trees), bounded columns, indexes and destructive-migration review |
| Authorization and audit | Action catalog, row-scope inventory, audit vocabulary checks, and the anchor comparison that catches a tail rewritten with its links recomputed |
| Architecture | Package boundaries, port wiring, lifecycle and resource inventories |
| Documentation | Public API/roadmap/quality claims, repository-path references, runbook link integrity, every `LIGHTNINGPOM_*` key a runbook names existing in the shipped configuration surfaces, the baseline's computable numbers (console test files, bundle bytes and chunks, conditional classes), the roadmap's capability rows being backed by shipped routes, and its stated boundaries still holding |
| Frontend | Biome, TypeScript, Vitest coverage, production build and chunk budgets |
| Secrets | Full-history and tracked-tree scans with SHA-256-pinned test-only exceptions |
| Release evidence | CycloneDX SBOM, commit attestation and Ed25519 signatures; the release script verifies the directory it publishes |

## Current baselines

- Contract counts: tenant actions 62 / platform actions 5, menu buttons 36, tables **115**, audit verbs **204**.
- Console tests: 127 test files; the case count is a reading from the run rather than a standing claim (734 on
  the last run, measured on 2026-12-14).
- Console coverage: 72.01% lines, 67.8% functions, 63.55% branches and 71.31% statements (floors: 65% lines, 65% functions, 58% branches and 65% statements); measured on 2026-12-14 after the read-failure hook and the pipeline read helper were extracted.
- Console bundle: 3,374,952 bytes across 59 chunks; largest chunk 414,714 bytes. The budget is the delivery-side ceiling in `BundleSizeInventoryTest`, raised from 3,250,000 to 3,350,000 on 2026-12-07 when the lazy AI chat/model-settings screen and SSE client took the measurement to 3,281,240, the Markdown renderer later took it to 3,285,079, the MCP/knowledge screens with the typography pass later took it to 3,303,992, the generated API contract refresh took it to 3,303,991, the MANAGE_FILES gate on the asset file actions took it to 3,304,166, the stream's overall deadline took it to 3,304,600, and the deadline's race against a hanging body read took it to 3,305,015; the external MCP server screens and the refreshed API contract took it to 3,350,239 and the ceiling to 3,360,000 on 2026-12-10, then to 3,380,000 when the dataset-driven knowledge screen, import/bench drawers and chat dataset selector took the measurement to 3,372,494; the foldable navigation sections with their compact dividers and scroll-edge fades took it to 3,351,952 on 2026-12-10; vendor chunks are unchanged and the largest is still the antd-vendor pair, at 414,714 bytes. The CSS ceiling rose from 52,000 to 52,600 the same day, measured 52,421 bytes, for the same navigation work; the AI chat toolbar moved it to 53,000 when the measured CSS reached 52,805 bytes; the knowledge import dropzone's shared classes moved the CSS ceiling to 53,300 when the measured CSS reached 53,234 bytes, and Taking the dropzone's static metrics out of inline style objects took the JavaScript total from 3,372,494 down to 3,372,303. The accessibility pass on the navigation fold heads and the MCP search button moved it to 3,372,439; the Apple HIG accessibility pass moved it to 3,375,710 and the CSS to 54,677 bytes, raising the CSS ceiling to 54,800; the read-failure hook and the shared pipeline read helper took the JavaScript total to 3,373,139 on 2026-12-14; the compact mobile header, preferences drawer and adaptive two-column KPI rules moved the CSS to 57,284 bytes and the ceiling to 58,000 on 2026-12-15, while the header fit tiers and accessibility fixes took the JavaScript total to 3,374,952 the same day.
- Architecture and documentation inventories run in the standalone gate; public-corpus checks cover API, roadmap, quality and repository-path claims.

## Release evidence

A release is produced by one command, `tools/release-batch.sh <private-key>`, and is not uploaded until
that command's own verifier (`--require-sha256 --require-attestation`) passes on the directory being
shipped. The directory carries three packages, a CycloneDX 1.6 SBOM of the reactor (119 components, 105
with hashes; measured on 2026-12-02), `attestation.json` binding the packages to a full commit SHA, and a
`.sig`/`.sha256` beside every one of those files. `.github/workflows/release.yml` runs the same command
on `v*` tags with the key from `RELEASE_SIGNING_KEY`; Gitee Go has no release stage yet, so that channel
is still an operator running the same command. `ReleaseEvidenceInventoryTest` fails when the entry point
stops verifying what it signs, when the attestation grows its own signing path, or when the workflow
re-implements the sequence instead of calling it.

Every push carries the counterpart of that release evidence: `tools/push-evidence.sh` reads the gate
artefacts left on disk (surefire/failsafe reports and the JaCoCo CSV), counts the controller mappings,
and writes `work/gate-logs/push-<short-sha>/evidence.json` bound to the full commit SHA. Both pipelines
run it; the GitHub job archives the directory as a build artifact. The file records only what it can read
- a gate that did not run leaves no report - and a failed step never reaches it because the shell stops
first.

## Test coverage

A production package is expected to carry a same-named test package in its own module; the count is taken per (module, package), so a test package in another bundle does not answer for it. The two deliberate exceptions are the contract library and the protocol root: `next-core-tck`'s `com.lightningpom.tck` and `com.lightningpom.tck.support` hold the shared store contracts whose verification happens in each consumer's subclass (`*StoreTckTest`), so a self-test there would repeat the assertions the subclasses already run; `next-protocol`'s `com.lightningpom` holds only `package-info.java`. Every other module's main packages have a test counterpart, including the packages that were empty when this section was written - `core.ai`, `core.credential`, `core.docker`, `core.invite`, `core.mcp`, `core.observation`, `core.service`, `core.terminal`, `core.variable`, `controlplane.error`, `controlplane.http`, `controlplane.logging`, `controlplane.variable` and `infra.standalone.config`.

The MySQL and PostgreSQL store TCK subclasses (`Mysql*TckTest`, `Postgres*TckTest`) step aside unless their engine properties name a server, and their claim is owned by the real-engine gate below rather than by either delivery profile: that skip is the design, not a gap.

## Real-engine gates

The default gate still skips live MySQL, live PostgreSQL, live Nacos and real-browser cases visibly. Those skips are not passing measurements. One command runs the exact tests behind each skip:

```bash
bash tools/real-engines.sh mysql     # 25 MySQL-conditional classes; needs MySQL 26 on 127.0.0.1:3306
bash tools/real-engines.sh postgres  # PostgreSQL with pgvector: migration, dialect, pipeline TCK and KB retrieval tests;
                                      # the cluster-profile suites still name their engine through MySQL properties
bash tools/real-engines.sh browser   # ui-tests profile + headless Chrome; needs pnpm and Chrome. The terminal
                                      # suite joins when LIGHTNINGPOM_E2E_SSH_* names a host, as CI's service does
bash tools/real-engines.sh docker    # live daemon; image is LIGHTNINGPOM_TEST_DOCKER_IMAGE (default alpine:latest)
bash tools/real-engines.sh svn       # real svnserve on loopback; needs svn, svnadmin and svnserve
bash tools/real-engines.sh nacos     # ClusterConfigOnNacosTest; needs LIGHTNINGPOM_NACOS_ADDR/NAMESPACE
```

The PostgreSQL gate reads `LIGHTNINGPOM_TEST_POSTGRESQL_URL`, `LIGHTNINGPOM_TEST_POSTGRESQL_USER` and
`LIGHTNINGPOM_TEST_POSTGRESQL_PASSWORD`; point it at a disposable schema-free database. The MySQL gate uses the
`LIGHTNINGPOM_TEST_MYSQL_*` counterparts.

## Windows and stability

The agent is the Windows-facing component, so `.github/workflows/windows.yml` runs its suite on
`windows-latest` when the agent, protocol or shared dependencies move. The Linux delivery gate still
compiles the same sources; this job executes the Windows branches for path handling, process launching,
symlink/junction upgrades and service configuration. POSIX-only shapes (world-writable directories,
symlinks the runner cannot create) step aside visibly rather than failing on an environment limitation.

`.github/workflows/soak.yml` boots the packaged standalone control plane and drives the real
CSRF/cookie sign-in plus the read routes an idle console uses for five minutes, then fails on an
unexpected response rate above 1% or a p95 above 1.5s. It runs weekly and on manual dispatch with a
configurable duration and concurrency. `tools/soak-test.mjs` is the same driver an operator can run
against any deployment; it is deliberately outside the Maven reactor because the default gates must
not need a booted process. This is a stability check, not a throughput benchmark: it does not replace
capacity planning or a sustained multi-hour soak against a production-sized database.

`.github/workflows/real-engines.yml` runs the MySQL, PostgreSQL, browser, Docker and SVN gates on every push and pull request, using MySQL 26 and PostgreSQL 17 + pgvector service containers, the runner's Chrome and Docker daemon, and an `apt`-installed Subversion client. The browser job also supplies a loopback SSH service so the terminal suite is one of the four e2e files the gate demands rather than a manual extra. The SVN suite creates its own `svnadmin` repository and serves it with `svnserve` on loopback, so no external endpoint is required. Nacos needs an operator-owned namespace and therefore runs only on manual dispatch with `LIGHTNINGPOM_NACOS_ADDR` and `LIGHTNINGPOM_NACOS_NAMESPACE`. `.github/workflows/postgresql.yml` keeps the weekly PostgreSQL rerun, but the same gate is now on the push path. Measured 2026-12-05: the PostgreSQL gate ran 622 cases with 0 failures and 128 skips against PostgreSQL 19 + pgvector 0.8.7, including the `<=>`/HNSW and GIN retrieval assertions. The same sweep measured MySQL (infra + cluster verify + contract), Nacos 3.3.0, Docker (11 cases, 2 skips), SVN (7 cases) and the browser E2E gate green; the exact commands and any sandbox-only cleanup limits are recorded with the run, not claimed here as portable numbers. Gitee Go has no service containers or browser in its image, so its push gate does not claim these engines; the same script is the local and hosted entry point.
