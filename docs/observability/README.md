# Observability and SLOs

LightningPom publishes Micrometer metrics on `/actuator/prometheus`, W3C-distributed traces through
Micrometer Tracing bridged to OpenTelemetry, and structured JSON logs as an opt-in deployment mode.
Each control-plane service exposes its own endpoints; in standalone mode all eight processes share
`localhost` ports, and in cluster mode each service is scraped independently.

## Health probes

| Endpoint | Purpose | Audience |
|---|---|---|
| `/actuator/health` | Aggregate status, component details for operator roles | Anonymous status / operator details |
| `/actuator/health/liveness` | Process is alive; restart when it fails | Orchestrator, anonymous |
| `/actuator/health/readiness` | Process can serve traffic; remove from load balancing when it fails | Orchestrator, anonymous |

Only `health`, `metrics` and `prometheus` are exposed under `/actuator`; `env`, `beans`, `loggers`,
heap dumps and shutdown remain unexposed. A scraper can present `lightningpom.metrics.token` as a
bearer token on `/actuator/prometheus`, or sign in as an operator.

## Correlation and tracing

- `RequestIdFilter` accepts a bounded `X-Request-Id` or mints a UUID, puts it in MDC as `requestId`,
  and echoes it on the response.
- Micrometer Tracing creates a W3C `traceparent` for HTTP calls, puts `traceId` and `spanId` in MDC,
  and consumes `W3C`, `B3` and `B3_MULTI` headers on entry. `requestId` is configured as a W3C
  baggage correlation field, so one correlation id spans gateway, internal services and agent frames.
- Both log patterns include `requestId`, `traceId`, `spanId` and the pipeline context fields
  (`tenantId`, `runId`, `stageRunId`, `attempt`, `instanceKey`, `chainId`, `grantId`).
- Sampling defaults to `0.1` and is tunable with `LIGHTNINGPOM_TRACING_SAMPLING_PROBABILITY`.
  No OTLP collector is assumed: setting `MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENDPOINT` enables span export.

## Structured JSON logs

Set `LOGGING_CONFIG=classpath:logback-json-spring.xml` to emit newline-delimited JSON on both console
and the rolling file. `JsonLogEncoder` writes timestamp, level, service, thread, logger, message,
stack trace and the fixed allowlist of MDC correlation fields, with JSON escaping and a 128-character
bound on MDC values. The default text layout stays unchanged for local terminals.

## Core SLO signals

| Signal | Metric | Source |
|---|---|---|
| Internal door error rate | `lightningpom.internal.calls{outcome="accepted|rejected"}` | `InternalServiceTokenFilter` |
| Internal door rate ceiling hits | `lightningpom.internal.rate_limited` | `InternalServiceTokenFilter` |
| Pipeline outbox latency | `pipeline_chain_dispatch_latency_seconds` | `PipelineMetrics.chainDispatched` |
| Active agent sessions and connections | `lightningpom.agent.sessions.active`, `lightningpom.agent.connections.open` | `AccessGatewayConfiguration` |
| Session close / frame health | `lightningpom.agent.sessions.closed`, `lightningpom.agent.frames.ignored` | `ControlPlaneMetrics` |
| Database lock wait / connection acquisition | `hikaricp_connections_acquire_seconds` | HikariCP Micrometer binding |
| SSE stream interruption | `lightningpom.sse.streams{outcome="sent|interrupted"}` | `InternalSse` |
| Scheduler and audit health | `lightningpom.scheduler.failures`, `lightningpom.audit.gaps` | `ControlPlaneMetrics` |

`prometheus-alerts.yml` in this directory holds a Prometheus rule group with starting thresholds for
these signals. Load it through `rule_files` and tune the thresholds against a measured deployment
before enabling paging.

## Load and soak baselines

`tools/soak-test.mjs` is a dependency-free load driver against a running service: it signs in through
the real cookie + CSRF handshake and repeatedly exercises read routes (`--routes` overrides the default
session routes), reporting p50/p95/p99 latency
and error rate with configurable duration and concurrency. The gate fails when the error rate exceeds
`--max-error-rate` (default 1%), p95 exceeds `--max-p95-ms` (default 1500 ms), or p99 exceeds
`--max-p99-ms` (default 3000 ms). `tools/perf-gate.sh` runs the JVM microbenchmarks behind
`-Dlightningpom.perf.run=true`. The GitHub `soak.yml` workflow schedules the soak run.

Three path-specific baselines cover the remaining request shapes, each pairing a local driver with
explicit p95/error-rate gates (`docs/runbooks/capacity-planning.md` §1.3 records reference readings):

- `tools/sse-baseline.mjs` runs a local OpenAI-compatible stub and drives concurrent
  `POST /api/v1/ai/chat` streams, recording time-to-first-event and time-to-done (`--max-first-event-p95-ms`,
  `--max-p95-ms`, `--max-error-rate`).
- `tools/pipeline-baseline.mjs` creates throwaway APPROVAL-only pipelines, triggers MANUAL runs and
  cancels them, recording trigger-accept latency (`--max-p95-ms`, `--max-error-rate`).
- `tools/agent-baseline.mjs` enrolls the packaged `next-agent` over its WebSocket session, then times
  chunked upload/download round trips (`--max-upload-p95-ms`, `--max-download-p95-ms`, `--max-error-rate`).

All three exit non-zero when a gate is exceeded, and are reference baselines rather than a production
capacity promise; the Prometheus SLO signals above stay the machine-readable contract a heavier
k6/Gatling suite would compare against.
