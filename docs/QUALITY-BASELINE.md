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

- Contract counts: tenant actions 54 / platform actions 4, menu buttons 34, tables **101**, audit verbs **178**.
- Console tests: 475 tests across 90 files.
- Console coverage: 69.35% lines, 66.45% functions, 60.37% branches and 68.03% statements (floors: 65% lines, 65% functions, 58% branches and 65% statements).
- Console bundle: 2,979,691 bytes across 48 chunks; largest chunk 388,816 bytes.
- Architecture and documentation inventories run in the standalone gate; public-corpus checks cover API, roadmap, quality and repository-path claims.

## Real-engine gates

The default gate still skips live MySQL, live Nacos and real-browser cases visibly. Those skips are not passing measurements. One command runs the exact tests behind each skip:

```bash
bash tools/real-engines.sh mysql     # 22 MySQL-conditional classes; needs MySQL 26 on 127.0.0.1:3306
bash tools/real-engines.sh browser   # ui-tests profile + headless Chrome; needs pnpm and Chrome
bash tools/real-engines.sh nacos     # ClusterConfigOnNacosTest; needs LIGHTNINGPOM_NACOS_ADDR/NAMESPACE
```

`.github/workflows/real-engines.yml` runs the MySQL and browser gates on every push and pull request, using a MySQL 26 service container and the runner's Chrome. Nacos needs an operator-owned namespace and therefore runs only on manual dispatch with `LIGHTNINGPOM_NACOS_ADDR` and `LIGHTNINGPOM_NACOS_NAMESPACE`. Gitee Go has no service containers or browser in its image, so its push gate does not claim these engines; the same script is the local and hosted entry point. Docker and SVN have no real-engine suites: their adapters are exercised through mocks and `ProcessBuilder` fakes.
