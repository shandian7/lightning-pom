-- V51: one row per build run (roadmap M7-5, T226).
--
-- The row is the tenant's history and the state machine's storage. Two things are deliberate:
--
-- 1. The number is per configuration and unique per tenant. It is also the directory segment on the runner
--    ({build/<config>/<no>/source}), so two runs sharing one number would share one workspace; the unique
--    index is the rule, and the adapter retries its allocation when a concurrent request wins the same one.
-- 2. The configuration reference is held by the engine. A run without its configuration is history nobody can
--    read - the same defect V50 removed from build_config. RESTRICT is the answer: a configuration with runs
--    is refused, and the store translates the refusal into the 409 the delete route already speaks.
--
-- The CHECK on the status is the five-state machine as data; the terminal-time rule is not expressed as a
-- CHECK because the transitions are written by one compare-and-set statement and a table-level invariant that
-- restated it would be a second source of truth for the same fact.

CREATE TABLE build_run (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    config_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    build_no BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    runner_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    requested_by VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    requested_at_epoch_millis BIGINT NOT NULL,
    started_at_epoch_millis BIGINT NULL,
    finished_at_epoch_millis BIGINT NULL,
    exit_code INT NULL,
    failure_reason VARCHAR(64) NULL COLLATE utf8mb4_bin,
    log_truncated BOOLEAN NOT NULL DEFAULT FALSE,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_build_run_number CHECK (build_no >= 1),
    CONSTRAINT ck_build_run_status CHECK (status IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED')),
    CONSTRAINT fk_build_run_config FOREIGN KEY (tenant_id, config_id)
        REFERENCES build_config (tenant_id, id) ON DELETE RESTRICT
);

CREATE UNIQUE INDEX uq_build_run_number ON build_run (tenant_id, config_id, build_no);
CREATE INDEX idx_build_run_config ON build_run (tenant_id, config_id, requested_at_epoch_millis);
