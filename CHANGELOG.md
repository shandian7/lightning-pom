# Changelog

All notable user-visible changes to LightningPom are documented here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/); versions follow
[Semantic Versioning](https://semver.org/).

## [Unreleased]

### Added

- Source-IP geolocation for the audit log: every audit entry now carries the recorded source address together with its derived scope (local, private, public) and place label, computed at read time from the offline dataset (`ip_geo_dataset`) so historical rows are relabelled without touching the hash chain. Platform administrators maintain the dataset under System settings (CSV upload or refresh from a configured URL, with an optional scheduled refresh), and operation audit events record the request peer address automatically.
- Feishu (Lark) bot webhook as a notification channel provider, signed inside the message body.
- Monitor items covering HTTP services, SSL certificates, TCP ports, node thresholds and service status: each has a check interval, alert repeat window, channel routing, check history with a trend view, and a notification log; the console lists them in a new Monitors tab of the alerts screen.


## [2.0.0] - 2026-12-23

### Changed

- The control plane is no longer one deployable: it is eight Spring Boot services - access-gateway (18081), identity-access (18082), asset-operations (18083), pipeline-build (18084), aigc (18085), observability (18086), system-config (18087) and audit-service (18088) - plus the agent and runner edge packages, ten deliverables in total. The gateway keeps the console shell and the agent WSS session as the only inbound surface and forwards `/api/**` by route table; service-to-service calls go through `/internal/**` behind one shared `LIGHTNINGPOM_INTERNAL_TOKEN`, and the console talks to the gateway alone.
- Module layout follows the same boundary: `next-common` stays a zero-I/O shared kernel, `next-runtime-io` carries JDK-only file I/O, `next-platform-starter` owns the JDBC adapters, migrations and internal-call helpers, and `next-service-clients` holds the shared cross-service HTTP adapters. Single-service kernel classes moved down into the module that uses them, and duplicated controller/crypto/port helpers converged onto the shared modules.
- The Spring generation is aligned to Spring Boot 4.2.0 and Spring Cloud 2026.0.0 (Cloud Alibaba remains 2025.1.0.0).
- A single-machine checkout now starts without Compose: every service's built-in `LIGHTNINGPOM_REMOTE_*_URL` fallback points at `http://127.0.0.1:<its port>`. `compose.yaml` still injects the service-name URLs on the container network, and the deployment runbook states both defaults.
- Audit chains gain a service dimension: `audit_outbox` is persisted in the same local transaction as the event and read cross-service.

### Added

- `GET /api/v1/audit/trail` reads the audit chain across services, so the console and external readers no longer depend on one service owning every row.
- Permanent architecture gates: `SharedKernelBoundaryTest` refuses file, channel, network and process-launch I/O in `next-common` and requires every top-level class to be referenced by at least two production modules or exempted with a written reason, and `DuplicateClassNameTest` is a shrink-only ratchet for the remaining deliberate name collisions.
- `InternalDoorBindingTest` guards that an internal door neither reads caller headers itself nor builds its own permission snapshot.
- The cluster profile follows Nacos 3.3.0, with the namespace passed through both the placeholder and the relaxed-binding variable the client actually binds.

### Fixed

- The cluster assembly test now builds the real asset-side bean graph instead of expecting a monolithic context, and the asset credential contract test starts two asset-operations instances.
- `next-agent/target/lib` is wiped before runtime libraries are staged, so an incremental verify can no longer leave jars from an older dependency version beside the repackaged manifest.
- `THIRD-PARTY-NOTICES.md` is re-synced to the resolved cluster dependency tree after the Spring upgrade.

## [1.0.0] - 2026-12-14

### Added

- External MCP servers: a tenant-owned registry of Streamable HTTP MCP servers with their reviewed tool catalogue, and an AI chat that calls the approved read-only tools. An administrator configures a server and its headers, tests the connection, syncs the catalogue and approves each tool by name; a tool reaches the model only after that review, only while it is classified read-only, and only while its definition is unchanged. Headers are sealed with AES-GCM under an AAD bound to the tenant and the server id, are never returned in any answer, and are re-sealed with the other credentials by the keyring rotation. The console shows the tool name, masked arguments, the output excerpt, the running state and the error for every call.
- Knowledge datasets and AI knowledge injection: tenant-owned `kb_dataset` rows with their own routes, a console page, a `USE_KB_SEARCH` permission and dataset audit verbs. A chat that names dataset ids injects the top-K hits as a leading system message and reports them as `kb_trace` and `kb_sources`, and a read-only `kb_search` tool joins the chat tool surface.
- Console navigation regrouped into Nodes & monitoring, AI capabilities, Build & release and System management, with foldable sections, scroll-edge fades and a shared code-and-title head on every screen. MCP access and the operations knowledge base move to their own screens, and the old `#/system/mcp` and `#/system/kb` hashes redirect instead of dead-ending.

### Changed

- AI configuration is no longer admitted by deployment policy: the allowed-models, allowed-base-urls and allowed-provider-hosts lists are gone from `application.yml` and `AiProperties`, the platform catalogue (`ai_provider` / `ai_model`) becomes the single answer to which models exist, a saved base URL only has to be an absolute URI, and a tenant with neither a usable catalogue row nor sealed `AI_*` variables resolves to NONE with the chat empty state pointing at Model settings.
- Knowledge-base retrieval scores and ranks only the top-K chunks with a bounded heap after one precomputed query norm - about twice as fast on the in-process linear scan, with results pinned bit-identical to the full-sort path.

### Fixed

- Permission contexts fail closed: a request thread with no bound snapshot, or one whose token cannot be resolved, is refused instead of falling back to a tenant-wide scope; only named background entries keep the legacy permit, and an inventory test refuses a dangling name.
- Row scope and caller identity closed across the surface: MCP registration refuses a role the caller cannot itself grant, a synthesized token carries the caller's real permission snapshot, tenant password/MFA/status paths refuse a platform-admin target from a non-admin, file browse/write, agent upgrade, release rollback and the script run list ask for their row scope, and the audit chain verifier requires tenant-wide `READ_AUDIT`.
- Protocol resilience: an unknown frame type is skipped instead of closing the session and every other transfer on that machine, an upgrade package is paced by a four-chunk acknowledgement window so a large package no longer overruns the send queue, and the build hook keeps a delivery ledger so a signature replay inside its window starts one build and answers 409.
- A backup timeout now destroys the whole descendant tree rather than only the direct shell, so a grandchild holding stdout open can no longer stretch a one-second timeout; sub-second queue-aging windows fall back to the default divisor.
- Console accessibility follows the Apple HIG pass: the text-size control reaches CSS px, the AntD numeric tokens and the ECharts canvas through one root zoom, a 7:1 Increase Contrast tier covers `prefers-contrast` and forced-colors, and sub-12px semantic labels are lifted.
- MCP follow-up gaps closed: client metrics, a per-tenant cache ceiling under a stable `MCP_CACHE_LIMIT`, refusal of approvals whose tool schema cannot be projected, and a cancel that wins over a truncated SSE protocol error.

### Security

- Outbound MCP calls pass one network guard: HTTPS by default, no userinfo, query or fragment in the configured URL, a resolver that checks every resolved address before the connection is made, and no redirect following; private, loopback and cloud-metadata targets are blocked unless a deployment says otherwise. Only administrator-approved read-only tools are offered to a model, each remote tool name is mapped to an internal name per run, and the loop is bounded at 8 model rounds, 24 tool calls and 32,000 characters per result; stopping the answer, a disconnecting browser or a timeout cancels the model stream and the in-flight tool call. External write tools stay closed in P0.
- Credentials and downgrade guard: Git URLs refuse SSH userinfo passwords instead of normalising them into the stored URL, the audit and the runner frame; credential rotation covers SVN repository secrets; and a platform upgrade refuses a target older than the running version unless a platform administrator forces it while echoing the running version, which is audited.

## [0.3.0] - 2026-12-07

### Added

- An AI capability set: a platform provider catalogue with per-tenant credentials and selection, OpenAI-compatible streaming chat and embeddings, console screens for providers/credentials/preferences, an outbound model allowlist, and audit accounting.
- The MCP tool surface: read/write tools behind a client registry with revocation, a management page, a stdio bridge, and a tenant+client-bound `Mcp-Session-Id` (30 minutes) with SSE responses.
- A RAG knowledge base on pgvector: vector, full-text and hybrid retrieval with a benchmark.
- PostgreSQL as a first-class third dialect beside SQLite and MySQL: terminal schema baseline (102 tables, 282 indexes, 75 foreign keys), vendor-branched stores, a compose `pg` profile on pgvector, and dialect gates.
- Cross-tenant invite codes for grants and template shares: one side mints an opaque code, the other pastes it, previews what accepting means, and confirms; only a SHA-256 of the code is stored and it is shown once.
- Tenant lifecycle hardening: a server-owned login directory (reserved STANDALONE entry plus ACTIVE non-HIDDEN tenants), self-serve switch and ceiling, PUBLIC/HIDDEN visibility, session termination when a tenant is suspended, and a tenant name search.
- Console UX programme phases one to four: entity selectors replace raw-id inputs on the eight P0 forms, readable names in list views, enum vocabularies, a UserDirectory read that resolves actor ids in one page, and a `q` search across agents, scripts, build configs, channels, assets and platform tenants.

### Changed

- Metric history retention windows are judged by the window's end (`to`) rather than its start, so a window exactly one retention period old no longer drifts into rejection while in flight.
- Toolchain plugins bumped (Spotless, maven-assembly, dependency-check, Pitest).

### Fixed

- Disabled AI providers are hidden from tenant owners; the full catalogue including disabled rows remains a platform-administrator view.
- Two pre-existing architecture-test baseline mismatches repaired (console CSS ceiling, quality-baseline bundle figures).
- Nine Biome formatting violations that failed `pnpm check`.

### Security

- The MCP endpoint joins the password-rotation and MFA-enrolment guard exemptions: an MCP client is a bearer-token machine principal with no password or factor.
- Invite redemption is a single conditional update that files the grant or share atomically; same-tenant redemption is refused, both tenants are audited, preview and redeem are rate limited per user and tenant, and no route enumerates another tenant's names from an arbitrary id.
- The permission snapshot cache is keyed on `tenant_member_rbac.version`, bumped in-transaction by membership, role and platform-admin writes.

## [0.2.2] - 2026-12-04

### Fixed

- A refused command could not be closed. The `command_run` CHECK only admitted the four transport reasons, so
  writing `POLICY_REFUSED:<code>` failed and the row stayed in RUNNING forever, answering "still running" for a
  command the machine had already refused. It now admits refusals by prefix, plus
  `AGENT_POLICY_UNSUPPORTED`, and `failure_reason` widens to 64 characters.

### Added

- Command execution policy on the agent: a working directory must resolve inside a locally declared
  execution root, and the child environment is assembled from a fixed baseline instead of inheriting
  the agent's own (which carried enrollment codes and deployment credentials). Refusals are a terminal
  state with a code (`EXEC_*`) rather than a timeout.
- `COMMAND_DISPATCH_V2` plus the `exec.policy` capability: `rootId` + `relativePath` replace the
  peer-chosen absolute path, with proof fields (`policyId`, cwd, env names and digest) on the result.
  A control plane only sends V2 to a machine that advertised the capability and refuses by name
  otherwise. The command request no longer accepts an absolute `workingDirectory`.
- `COMMAND_ENVIRONMENT` separates "may choose a command's environment" from "may dispatch a command".
  Without it the overlay is dropped rather than the command refused, and the run row says so.
- Audit anchoring reports the last anchor verdict, its age and a disabled counter; a cluster profile
  must state explicitly whether anchoring is on or off, and a profile that says neither fails to start.
- Bounded retries for idempotent outbound GETs (OIDC metadata/JWKS, release lookups), honouring
  `Retry-After`; token and code exchanges stay single-shot.
- The agent refuses an upgrade package older than the version it runs; `--allow-downgrade` is the only
  way to let one through, and it is local configuration.
- Agent upgrades are judged before any byte moves: the signed package declares the protocol range it
  speaks and the oldest machine it accepts, a rollout cohort label holds every other machine back by
  name, and a version whose recent attempts keep failing pauses new ones until the cause is fixed.
- The run row keeps the execution proof the machine reported - which rulebook decided, which root and
  relative directory were used, the environment names and digest, and for a refused command its reason code
  and field - so one read answers "why did this run go the way it did" without opening the audit trail.
  The console shows the refusal code next to the result.

### Changed

- The command channel protocol moves to 2.0: `COMMAND_DISPATCH_V2(93)` is the only command frame and the
  legacy `COMMAND_DISPATCH(6)`/`CommandDispatch` is deleted, so there is no second way for a sender to
  name an absolute directory. Signed packages declare the 2.0–2.99 range, and an upgrade is refused by
  name when the package and the machine disagree on the major version.
- The agent's execution policy now defaults to `enforce`. A machine that has not declared an execution root
  refuses to start rather than running everything, which is the honest answer on a first deployment; a host
  that wants to watch what would be refused first still opts into `shadow`, and it must name a sunset date.
- Pagination is one `PageRequest` everywhere; the audit-chain cursor stays a registered exception.
- `PipelineExecutor` is split into planner, lease, artifact, notification and approval collaborators,
  with behaviour unchanged.
- Controllers reach storage through use cases; the asset, pipeline-run and service controllers no
  longer skip the layer that carries authorization.
- `S3ObjectStore` bounds connect, request and body size; a hung store no longer holds a request thread.
- The audit-gap block repeated in 21 places is one helper, so a fix is one edit.

### Security

- SMTP alert channels go through the same outbound policy as webhooks (loopback, private, link-local
  and metadata addresses are refused before a socket opens), and cleartext SMTP is refused at creation.
- The agent's systemd unit ships host hardening: `UMask=0077`, `KillMode=control-group`, private
  `/tmp`, no core dumps, no setuid/setgid files and an empty capability set. `NoNewPrivileges` and
  `ProtectSystem` are documented as opt-in because they change how the service restarts and where an
  execution root may live.

## [0.2.1] - 2026-11-30

### Added

- Pipeline capability pack close-out: per-key run slots and a tenant-wide run page in the
  JDBC pipeline store, per-chain event pages, and a MySQL `SKIP LOCKED` claim path.
- Resource-style pipeline trigger routes: `POST /api/v1/pipelines/{id}/triggers` creation,
  optimistic-locked `PATCH` and `DELETE /api/v1/pipeline-triggers/{triggerId}`; the action and
  menu catalogs cover the new capability menus (V138-V141, dual dialect).
- Console: cross-tenant chain grants screen, counterparty and recent-event views, and
  run-graph lineage; idempotent v1 run replay semantics are documented (same key returns the
  original run, no parameter comparison).
- Gate coverage for the new store paths on SQLite plus route, replay, migration,
  port-wiring and row-scope inventory entries.

### Changed

- Behavior-preserving Java 25 modernization across modules: collection access, functional
  interfaces, thread creation, exception parameters and byte encoding.

## [0.2.0] - 2026-11-29

### Added

- Phase-three 3E.2 cross-tenant pipeline template sharing: approved portable
  previews, required recipient-side resource bindings, parameter defaults and
  instantiation into an independent tenant-local definition; shared entries are
  read-only and revocation blocks only future instantiation.
- Phase-three 3E.3 enterprise admission: durable run/stage queue facts, token CAS,
  priority/tenant-weight/aging ordering, TTL and queue-depth guards, resource
  locks, tenant/definition/global quotas with MySQL current reads, manual
  admit/expire, queue/quota audit, SLO timers/probes, operational meters and a
  platform-admin console.
- Phase-three 3E.1 cross-tenant pipeline grants: INBOUND applications, counterparty
  approval into an OUTBOUND mirror under the same grant id, revocation on either
  side disabling both, OWNER-only `MANAGE_PIPELINE_GRANTS`, granted cross-tenant
  chain edges re-validated on both sides at dispatch with GRANT_REQUIRED and
  GRANT_EXPIRED skip reasons, and dual-tenant audit with V135 verbs.
- Phase-three 3D pipeline workbench: SVG graph editing with drag/connect,
  auto-layout, zoom/minimap, multi-select copy/paste and undo/redo; node
  inspection and graph validation; revision diff/restore; template subgraph
  insertion; JSON/YAML import/export; and a live run graph with attempts,
  instances, critical path, blocking reasons, outputs, logs and artifacts.
  Edge conditions are now editable on the canvas (SUCCESS/FAILURE/PARTIAL/
  ANY_TERMINAL/ALWAYS or a boolean expression); canvas nodes carry
  orchestration badges (matrix, loops, sub-pipeline, approval, retry, join
  mode, concurrency key, condition) with a configuration summary; the stage
  inspector edits every v2 orchestration field (dependencies, conditions,
  join, retry, matrix, repeat, sub-pipeline, outputs, concurrency key);
  new definitions can opt into v2 authoring and existing drafts support a
  dry-run simulation panel; the run graph collapses matrix/loop instances,
  explains why a stage has not run, shows approval quorum and translated
  blocking reasons, and a 100-node/512-edge render budget is tested.
- Phase-three 3C advanced orchestration: ANY/QUORUM short-circuiting,
  matrices/dynamic fan-out, FOR_EACH/WHILE loops, BRANCH quorum votes,
  instance-aware run details and idempotent manual stage/instance retry.
- Phase-three 3B.2 same-tenant pipeline chains: validated chain configuration,
  durable terminal-run outbox, idempotent dispatch, SKIP/QUEUE handling, lineage
  and TTL guards, chain-event history in the console, and audit/metrics support.

### Changed

- MFA is now optional by default. Only accounts that explicitly enable and confirm an
  authenticator are challenged at sign-in; role-based enrollment remains available as an
  explicit deployment policy.

## [0.1.0] - 2026-11-24

### Added

- First open-source release: control plane, agent, runner and console under the Apache
  License, Version 2.0.
- Standalone (SQLite) and cluster (MySQL, optional Nacos) delivery profiles.
- Console shipped as built assets inside the executable jar.

### Fixed

- Light-theme informational text now meets WCAG AA contrast.
- Public documentation is limited to API contracts, the roadmap, quality baseline and user-facing runbooks.
- Secret scanning now pins test-only exceptions by SHA-256 and exact finding location.

### Notes

- `v0.0.x` tags are pre-release and are not supported.
