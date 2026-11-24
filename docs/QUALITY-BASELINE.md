# Quality baseline

LightningPom uses deterministic local gates, architecture inventories and conditional real-engine suites. A green default gate proves the standalone/SQLite and mocked-engine surface; it does not prove live MySQL, Nacos, Docker, SVN or browser behaviour.

## Required checks

```bash
./mvnw -B -ntp -Pstandalone clean verify
./mvnw -B -ntp -Pcluster clean verify
(cd ui && pnpm check && pnpm test:coverage && pnpm typecheck && pnpm build && pnpm check:bundle)
node tools/gitleaks-scan.mjs
node tools/gitleaks-scan.mjs --no-git
```

The repository pre-push hook repeats the version, bundle and secret checks after `bash tools/install-hooks.sh` is run.

## Automated contracts

| Surface | Guard |
|---|---|
| HTTP routes and bilingual contract | Controller inventory, route parity and response-field checks |
| WebSocket frames | Protocol codec and wire contract tests |
| Migrations and schema | SQLite/MySQL parity, bounded columns, indexes and destructive-migration review |
| Authorization and audit | Action catalog, row-scope inventory and audit vocabulary checks |
| Architecture | Package boundaries, port wiring, lifecycle and resource inventories |
| Documentation | Public API/roadmap/quality claims and repository-path references |
| Frontend | Biome, TypeScript, Vitest coverage, production build and chunk budgets |
| Secrets | Full-history and tracked-tree scans with SHA-256-pinned test-only exceptions |

## Current baselines

- Contract counts: tenant actions 44 / platform actions 3, menu buttons 20, tables **71**, audit verbs **131**.
- Console tests: 336 tests across 64 files.
- Console coverage floors: 50% lines, 50% functions, 45% branches and 50% statements.
- Console bundle: 2,720,433 bytes across 42 chunks; largest chunk 561,449 bytes.
- Architecture and documentation inventories run in the standalone gate; public-corpus checks cover API, roadmap, quality and repository-path claims.

## Conditional suites

The default gate skips live MySQL, live Nacos, real-browser and external-engine cases visibly. Those suites require operator-provided infrastructure and credentials; see the operational runbooks and CI workflow definitions. A skipped case is not a passing real-engine measurement.
