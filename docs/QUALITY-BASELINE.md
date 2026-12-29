# Quality baseline

LightningPom uses deterministic local gates, architecture inventories and conditional
real-engine suites. A green default gate proves the standalone/SQLite and mocked-engine
surface; it does not prove live MySQL, live PostgreSQL, live Nacos, Docker, SVN or browser
behaviour.

The machine-readable snapshot of every reading below lives in
[quality-baseline.tsv](quality-baseline.tsv). Architecture decisions behind these gates are
in [docs/adr/](adr/README.md).

## Required checks

```bash
./mvnw -B -ntp -Pstandalone clean verify
./mvnw -B -ntp -Pcluster clean verify
(cd ui && pnpm check && pnpm test:coverage && pnpm typecheck && pnpm build && pnpm check:bundle)
bash tools/install-gitleaks.sh
node tools/gitleaks-scan.mjs
node tools/gitleaks-scan.mjs --no-git
```

The repository pre-push hook repeats the version, bundle and secret checks after
`bash tools/install-hooks.sh`. Both delivery pipelines run the same secret scan;
`tools/install-gitleaks.sh` downloads the pinned release, verifies its SHA-256 and installs
it under `tools/.tools/bin`, so CI does not depend on a preinstalled scanner. `pnpm check` is
the frontend's whole static gate: Biome, the UX anti-pattern scan, the typography and
inline-style guards, the component-size ratchet, the clone ratchet, the bundle budget and the
generated-contract shape check.

## Automated contracts

| Surface | Guard |
|---|---|
| HTTP routes and bilingual contract | Controller inventory, route parity and response-field checks |
| WebSocket frames | Protocol codec and wire contract tests |
| Migrations and schema | SQLite/MySQL/PostgreSQL parity (PostgreSQL is fresh-deploy only: one terminal-state baseline plus increments, with no in-place history equivalent to the 162-step SQLite/MySQL trees); every SQLite/MySQL slice above V150 must be named by a PostgreSQL increment or registered in `postgresql-parity-exemptions.tsv`; bounded columns, indexes and destructive-migration review |
| Authorization and audit | Action catalog, row-scope inventory, audit vocabulary checks, and the anchor comparison that catches a tail rewritten with its links recomputed |
| Architecture | Package boundaries, port wiring, lifecycle and resource inventories; source-size ratchets for wide records (`record-shape-baseline.tsv`), oversized controllers (`controller-size-baseline.tsv`), main-source files above 400 lines (`source-size-baseline.tsv`) and empty catch blocks (`empty-catch-baseline.tsv`), all shrinking-only |
| Documentation | Public API/roadmap/quality claims, repository-path references, runbook link integrity, every `LIGHTNINGPOM_*` key a runbook names existing in the shipped configuration surfaces, the baseline's computable numbers (console test files, bundle bytes and chunks, conditional classes), every tree-derived row of `quality-baseline.tsv` matching its owning baseline or committed slot, the roadmap's capability rows being backed by shipped routes, and its stated boundaries still holding |
| Frontend | Biome, TypeScript, Vitest coverage, production build, chunk budgets and per-route first-paint budgets |
| Secrets | Full-history and tracked-tree scans with SHA-256-pinned test-only exceptions |
| Release evidence | CycloneDX SBOM, commit attestation and Ed25519 signatures; the release script verifies the directory it publishes |

## Current baseline

- Contract counts: 348 routes, 88 frames, tenant actions 62 / platform actions 5, 49 menu
  rows with menu buttons 36, 165 migrations, tables **118** and audit verbs **204**.
- Console tests: 131 test files; the case count is a reading from the run rather than a standing
  claim (764 on the last run, measured on 2026-12-17).
- Console coverage: 74.81% lines, 70.62% functions, 65.58% branches and 74.06% statements (floors: 65% for all four); measured on 2026-12-24 by `pnpm test:coverage`.
- Console bundle: 3,381,826 bytes across 62 chunks; largest chunk 412,369 bytes. Entry first-paint JS: 1,505,989 bytes (English catalog lazy-loaded on demand). The JS
  budget is 3,410,000 bytes, CSS budget 58,000 bytes and per-chunk ceiling 600 KiB in
  `BundleSizeInventoryTest`; `ui/scripts/check-bundle-size.mjs` enforces the same delivery
  ceilings. On 2026-12-27, `ui/scripts/bundle-report.ts` added a build-time visualizer
  (`ui/reports/`, uploaded as a CI artifact) and `ui/scripts/check-route-budgets.mjs`
  enforces a separate first-paint ceiling for the shell entry and each of the 15 lazy routes,
  with 3% headroom over the measured closures in `ui/scripts/route-budget-baseline.json`.
- Real-engine inventory: 25 MySQL-conditional classes.
- Release SBOM: 119 components, 105 with hashes; measured on 2026-12-02.
- Static-analysis and code-health ratchets keep their own shrink-only TSV baselines beside
  the tests in `next-archtests/`: PMD, SpotBugs, clone detection, source size, controller
  size, record shape, empty catch, pipeline-store facade and resource lifecycle. Their rows
  may only decrease; regenerate with the owning test's write flag after a real fix.
- Virtual-thread pinning: the build targets JDK 25, where JEP 491 removed `synchronized` and
  `Object.wait()` pinning. `VirtualThreadPinningInventoryTest` guards the remaining first-party
  sources — no `native` method, no `System.load*`/FFM use, and no blocking wait inside a
  `static { ... }` initializer — and asserts the compiler release stays at 24+. `sqlite-jdbc`
  is the documented native boundary for the standalone profile; MySQL and PostgreSQL drivers
  are pure Java.
- Maven bootstrap: `.mvn/wrapper/maven-wrapper.properties` pins `distributionSha256Sum`
  (verified against the official Maven Central SHA-512 for 3.9.16), guarded by
  `MavenBootstrapInventoryTest`. `tools/mvnw-with-fallback.sh` probes the Aliyun proxy once
  before starting Maven and falls back to `tools/maven-settings-central.xml` (direct Central)
  when the mirror is unreachable; CI keeps its explicit `-s tools/maven-settings.xml`.

## Test coverage

A production package is expected to carry a same-named test package in its own module; the
count is taken per (module, package), so a test package in another bundle does not answer
for it. The deliberate exceptions are the shared store contracts: the `*.tck` packages
(`com.lightningpom.asset.tck`, `com.lightningpom.identity.tck`,
`com.lightningpom.pipeline.tck`, `com.lightningpom.platform.tck` and
`com.lightningpom.system.tck`) hold shared contracts verified in each consumer's subclass
(`*StoreTckTest`), so a self-test there would repeat assertions the subclasses already run.

The MySQL and PostgreSQL store TCK subclasses (`Mysql*TckTest`, `Postgres*TckTest`) step
aside unless their engine properties name a server. Their claim is owned by the real-engine
gate rather than either delivery profile: that skip is the design, not a gap.

Module-level JaCoCo floors are backed by per-package floors for the core security,
authorization, identity/RBAC, MCP and orchestration packages, recorded in
`next-archtests/package-coverage-floors.tsv` (15 rows, reading minus two points truncated to
two decimals; standalone and cluster readings agreed on 2026-12-27).
`PackageCoverageFloorInventoryTest` validates the derivation and package existence on every
run and, when a module's `target/site/jacoco/jacoco.csv` exists (as it does in `verify`),
fails if any listed package drops below its floor or vanishes from the report.

Mutation testing is the opt-in nightly complement (`tools/pitest-nightly.sh`,
`.github/workflows/pitest.yml`): PIT runs over `next-common` `core.security`, the `next-aigc`
MCP network guard and the `next-pipeline-build` expression/graph validators. The 2026-12-27
sweep generated 1083 mutations with 567 killed or timed out (overall test strength 75.70%);
per-scope strength floors live in `tools/pitest-baseline.tsv` (reading minus two points
truncated: 0.79, 0.75, 0.72). PIT never sits on the push path; the nightly job fails when a
scope drops below its floor and uploads the HTML/XML reports as an artifact.

Seeded property-based / fuzz tests (`FrameCodecPropertyFuzzTest`, `PipelinePropertyFuzzTest`)
exercise round-trip, monotonicity, cycle and exception-shape invariants over hundreds of
deterministic generated inputs without adding a test dependency, so failures reproduce from the
fixed seed. `tools/test-flaky-report.sh` reads the surefire/failsafe XML after both verify runs
and prints retry counters and the slowest suites into the CI log and GitHub step summary; it
reports stability without relaxing either gate.

## Real-engine gates

The default gate skips live MySQL, live PostgreSQL, live Nacos and real-browser cases
visibly. Those skips are not passing measurements. One command runs the exact tests behind
each skip:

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

The PostgreSQL gate reads `LIGHTNINGPOM_TEST_POSTGRESQL_URL`,
`LIGHTNINGPOM_TEST_POSTGRESQL_USER` and `LIGHTNINGPOM_TEST_POSTGRESQL_PASSWORD`; point it at
a disposable schema-free database. The MySQL gate uses the `LIGHTNINGPOM_TEST_MYSQL_*`
counterparts.

`.github/workflows/real-engines.yml` runs the MySQL, PostgreSQL, browser, Docker and SVN
gates on every push and pull request, using MySQL 26, PostgreSQL 17 + pgvector, the runner's
Chrome and Docker daemon, and an `apt`-installed Subversion client. The browser job also
supplies a loopback SSH service so the terminal suite runs as part of the e2e gate. The SVN
suite creates its own `svnadmin` repository and serves it with `svnserve` on loopback. Nacos
needs an operator-owned namespace and runs only on manual dispatch with
`LIGHTNINGPOM_NACOS_ADDR` and `LIGHTNINGPOM_NACOS_NAMESPACE`; the tested baseline is Nacos
3.3.0. `.github/workflows/postgresql.yml` keeps the weekly PostgreSQL rerun, while the same
gate is on the push path. A green PostgreSQL sweep on 2026-12-05 ran 622 cases with 0
failures and 128 skips against PostgreSQL 19 + pgvector 0.8.7, including the `<=>`/HNSW and
GIN retrieval assertions; the same sweep covered MySQL (infra + cluster verify + contract),
Nacos 3.3.0, Docker (11 cases, 2 skips), SVN (7 cases) and the browser E2E gate. Exact
commands and sandbox cleanup limits stay with the run rather than becoming portable claims.
Gitee Go has no service containers or browser in its image, so its push gate does not claim
these engines; `tools/real-engines.sh` is the local and hosted entry point.

## Windows and stability

The agent is the Windows-facing component, so `.github/workflows/windows.yml` runs its suite
on `windows-latest` when the agent, protocol or shared dependencies move. The Linux delivery
gate still compiles the same sources; this job executes the Windows branches for path
handling, process launching, symlink/junction upgrades and service configuration. POSIX-only
shapes (world-writable directories, symlinks the runner cannot create) step aside visibly
rather than failing on an environment limitation.

`.github/workflows/soak.yml` boots the packaged standalone control plane and drives the real
CSRF/cookie sign-in plus the read routes an idle console uses for five minutes, then fails on
an unexpected response rate above 1% or a p95 above 1.5s. It runs weekly and on manual
dispatch with a configurable duration and concurrency. `tools/soak-test.mjs` is the same
driver an operator can run against any deployment; it is deliberately outside the Maven
reactor because the default gates must not need a booted process. This is a stability check,
not a throughput benchmark: it does not replace capacity planning or a sustained multi-hour
soak against a production-sized database.

## Release evidence

A release is produced by one command, `tools/release-batch.sh <private-key>`, and is not
uploaded until its own verifier (`--require-sha256 --require-attestation`) passes on the
directory being shipped. The directory carries three packages, a CycloneDX 1.6 SBOM of the
reactor (119 components, 105 with hashes; measured on 2026-12-02), `attestation.json` binding
the packages to a full commit SHA, and a `.sig`/`.sha256` beside every one of those files.
`.github/workflows/release.yml` runs the same command on `v*` tags with the key from
`RELEASE_SIGNING_KEY`; Gitee Go has no release stage yet, so that channel is still an operator
running the same command. `ReleaseEvidenceInventoryTest` fails when the entry point stops
verifying what it signs, when the attestation grows its own signing path, or when the
workflow re-implements the sequence instead of calling it.

Every push carries the counterpart of that release evidence: `tools/push-evidence.sh` reads
the gate artefacts left on disk (surefire/failsafe reports and the JaCoCo CSV), counts the
controller mappings, and writes `work/gate-logs/push-<short-sha>/evidence.json` bound to the
full commit SHA. Both pipelines run it; the GitHub job archives the directory as a build
artifact. The file records only what it can read - a gate that did not run leaves no report -
and a failed step never reaches it because the shell stops first.
