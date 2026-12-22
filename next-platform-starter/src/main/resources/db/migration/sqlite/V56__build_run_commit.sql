-- V56: a build run names the commit it built, and a skipped run has its own terminal (T232, roadmap M7-7).
-- The MySQL half states the same three changes; this half explains the shape SQLite forces.
--
-- SQLite cannot alter a CHECK in place and has no ADD CONSTRAINT, so the state list is widened by rebuilding
-- build_run under its own name. The three triggers V51 installed are dropped first: renaming the table would
-- otherwise rewrite the trigger attached to build_config so that it pointed at the temporary name, and the
-- rebuilt table would end up with a delete guard watching a table that no longer exists.
--
-- commit_sha is what the next automatic start compares the branch head against, so the history says which
-- commit a run built (or found already built). It is nullable: a failure before the clone completed has no
-- commit to name. The column has no index - the only read is "latest succeeded run of this configuration",
-- which walks idx_build_run_config.
--
-- new_commit_only is the configuration's filter for automatic triggers; a manual start ignores it.

DROP TRIGGER IF EXISTS trg_build_run_config_insert;
DROP TRIGGER IF EXISTS trg_build_run_config_update;
DROP TRIGGER IF EXISTS trg_build_config_run_delete;

ALTER TABLE build_run RENAME TO build_run_pre_v56;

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
    commit_sha VARCHAR(64) NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_build_run_number CHECK (build_no >= 1),
    CONSTRAINT ck_build_run_status CHECK (status IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED', 'UP_TO_DATE')),
    CONSTRAINT fk_build_run_config FOREIGN KEY (tenant_id, config_id)
        REFERENCES build_config (tenant_id, id)
);

INSERT INTO build_run (tenant_id, id, config_id, build_no, status, runner_id, requested_by,
                       requested_at_epoch_millis, started_at_epoch_millis, finished_at_epoch_millis,
                       exit_code, failure_reason, log_truncated, commit_sha)
SELECT tenant_id, id, config_id, build_no, status, runner_id, requested_by,
       requested_at_epoch_millis, started_at_epoch_millis, finished_at_epoch_millis,
       exit_code, failure_reason, log_truncated, NULL
FROM build_run_pre_v56;

DROP TABLE build_run_pre_v56;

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

ALTER TABLE build_config ADD COLUMN new_commit_only INTEGER NOT NULL DEFAULT 0;
