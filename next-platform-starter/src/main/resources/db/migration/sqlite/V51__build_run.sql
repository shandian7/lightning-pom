-- V51: one row per build run (roadmap M7-5, T226). The MySQL half states the same table, key and indexes.
--
-- SQLite enforces a declared key only on a connection that set PRAGMA foreign_keys=ON, and that pragma is
-- per connection, so the triggers below are the part every connection gets: a run must name a configuration
-- that exists, and a configuration with runs may not be deleted. The declared key is the relational statement
-- of the same rule and what a connection with the pragma checks. Both trigger sentences carry the words the
-- adapter reads ("foreign key" and "build_run") to turn the refusal into the exception the route already
-- speaks.
--
-- The number is per configuration and unique per tenant: it is also the workspace segment on the runner, so a
-- duplicate is a shared directory rather than a cosmetic clash. The unique index is the rule and the adapter
-- retries its allocation when a concurrent request wins the same number.

CREATE TABLE build_run (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    config_id VARCHAR(36) NOT NULL,
    build_no BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL,
    runner_id VARCHAR(36) NOT NULL,
    requested_by VARCHAR(64) NOT NULL,
    requested_at_epoch_millis BIGINT NOT NULL,
    started_at_epoch_millis BIGINT NULL,
    finished_at_epoch_millis BIGINT NULL,
    exit_code INTEGER NULL,
    failure_reason VARCHAR(64) NULL,
    log_truncated INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_build_run_number CHECK (build_no >= 1),
    CONSTRAINT ck_build_run_status CHECK (status IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED')),
    CONSTRAINT fk_build_run_config FOREIGN KEY (tenant_id, config_id)
        REFERENCES build_config (tenant_id, id)
);

CREATE TRIGGER trg_build_run_config_insert BEFORE INSERT ON build_run
WHEN NOT EXISTS (
    SELECT 1 FROM build_config WHERE tenant_id = NEW.tenant_id AND id = NEW.config_id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_run.config_id points at no build_config row');
END;

CREATE TRIGGER trg_build_run_config_update BEFORE UPDATE OF config_id ON build_run
WHEN NOT EXISTS (
    SELECT 1 FROM build_config WHERE tenant_id = NEW.tenant_id AND id = NEW.config_id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_run.config_id points at no build_config row');
END;

CREATE TRIGGER trg_build_config_run_delete BEFORE DELETE ON build_config
WHEN EXISTS (
    SELECT 1 FROM build_run WHERE tenant_id = OLD.tenant_id AND config_id = OLD.id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_run rows still name this build_config');
END;

CREATE UNIQUE INDEX uq_build_run_number ON build_run (tenant_id, config_id, build_no);
CREATE INDEX idx_build_run_config ON build_run (tenant_id, config_id, requested_at_epoch_millis);
