-- V87: T274 -- release cancellation. Two schema facts and one vocabulary row move together.
--
-- SQLite cannot DROP a CHECK, so both tables are rebuilt the way V78 rebuilt alert_rule. A DROP TABLE also
-- invalidates every trigger that names the dropped table, including triggers that live on OTHER tables:
-- trg_build_run_release_delete and trg_build_run_release_batch_delete live on build_run but read
-- build_release, and trg_build_release_step_batch_insert / _target_insert live on build_release_step but read
-- the two tables being rebuilt. All of them must be dropped before either DROP and re-created verbatim after
-- both renames. No PRAGMA is emitted: V78 rebuilds with none, and FlywayMigrator sets only the quote
-- placeholder; the datasource's connection-init-sql is journal_mode=WAL only.

-- ---- triggers that reference the tables being rebuilt (drop first, restore verbatim at the end) ----
DROP TRIGGER IF EXISTS trg_build_release_run_insert;
DROP TRIGGER IF EXISTS trg_build_release_run_update;
DROP TRIGGER IF EXISTS trg_build_run_release_delete;
DROP TRIGGER IF EXISTS trg_build_release_batch_required;
DROP TRIGGER IF EXISTS trg_build_release_batch_insert;
DROP TRIGGER IF EXISTS trg_build_release_batch_update;
DROP TRIGGER IF EXISTS trg_build_release_step_target_delete;
DROP TRIGGER IF EXISTS trg_build_release_batch_run_insert;
DROP TRIGGER IF EXISTS trg_build_release_batch_run_update;
DROP TRIGGER IF EXISTS trg_build_run_release_batch_delete;
DROP TRIGGER IF EXISTS trg_build_release_batch_delete;
DROP TRIGGER IF EXISTS trg_build_release_batch_step_delete;
DROP TRIGGER IF EXISTS trg_build_release_step_batch_insert;
DROP TRIGGER IF EXISTS trg_build_release_step_target_insert;

-- ============================ build_release ============================
CREATE TABLE build_release_v87 (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    config_id VARCHAR(36) NOT NULL,
    run_id VARCHAR(36) NOT NULL,
    running_run_id VARCHAR(36) NULL,
    status VARCHAR(16) NOT NULL,
    target_agent_id VARCHAR(36) NOT NULL,
    root_id VARCHAR(64) NOT NULL,
    target_path VARCHAR(512) NOT NULL,
    replace_existing INTEGER NOT NULL DEFAULT 0,
    pre_script_id VARCHAR(36) NULL,
    post_script_id VARCHAR(36) NULL,
    requested_by VARCHAR(64) NOT NULL,
    requested_at_epoch_millis BIGINT NOT NULL,
    finished_at_epoch_millis BIGINT NULL,
    artifact_count INTEGER NOT NULL DEFAULT 0,
    artifact_bytes BIGINT NOT NULL DEFAULT 0,
    failure_reason VARCHAR(64) NULL,
    failure_detail VARCHAR(256) NULL,
    batch_id VARCHAR(36) NULL,
    started_at_epoch_millis BIGINT NULL,
    target_index INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_build_release_status CHECK (status IN ('RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED')),
    CONSTRAINT ck_build_release_count CHECK (artifact_count >= 0),
    CONSTRAINT fk_build_release_run FOREIGN KEY (tenant_id, run_id) REFERENCES build_run (tenant_id, id)
);

INSERT INTO build_release_v87 SELECT * FROM build_release;
DROP TABLE build_release;
ALTER TABLE build_release_v87 RENAME TO build_release;

-- uq_build_release_running is NOT restored here: V58 moved that name to build_release_batch.
CREATE INDEX idx_build_release_run ON build_release (tenant_id, run_id, requested_at_epoch_millis);
CREATE INDEX idx_build_release_batch ON build_release (tenant_id, batch_id);
CREATE UNIQUE INDEX uq_build_release_target ON build_release (tenant_id, batch_id, target_agent_id, root_id, target_path);

-- ============================ build_release_batch ============================
CREATE TABLE build_release_batch_v87 (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    config_id VARCHAR(36) NOT NULL,
    run_id VARCHAR(36) NOT NULL,
    running_run_id VARCHAR(36) NULL,
    status VARCHAR(16) NOT NULL,
    target_count INTEGER NOT NULL DEFAULT 0,
    succeeded_count INTEGER NOT NULL DEFAULT 0,
    failed_count INTEGER NOT NULL DEFAULT 0,
    pre_script_id VARCHAR(36) NULL,
    post_script_id VARCHAR(36) NULL,
    requested_by VARCHAR(64) NOT NULL,
    requested_at_epoch_millis BIGINT NOT NULL,
    finished_at_epoch_millis BIGINT NULL,
    artifact_count INTEGER NOT NULL DEFAULT 0,
    artifact_bytes BIGINT NOT NULL DEFAULT 0,
    failure_reason VARCHAR(64) NULL,
    failure_detail VARCHAR(256) NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_build_release_batch_status CHECK (status IN ('RUNNING', 'SUCCEEDED', 'PARTIAL', 'FAILED', 'CANCELLED')),
    CONSTRAINT ck_build_release_batch_counts CHECK (target_count >= 0 AND succeeded_count >= 0 AND failed_count >= 0 AND succeeded_count + failed_count <= target_count),
    CONSTRAINT fk_build_release_batch_run FOREIGN KEY (tenant_id, run_id) REFERENCES build_run (tenant_id, id)
);

INSERT INTO build_release_batch_v87 SELECT * FROM build_release_batch;
DROP TABLE build_release_batch;
ALTER TABLE build_release_batch_v87 RENAME TO build_release_batch;
ALTER TABLE build_release_batch ADD COLUMN cancel_requested BOOLEAN NOT NULL DEFAULT 0;

CREATE INDEX idx_build_release_batch_run ON build_release_batch (tenant_id, run_id, requested_at_epoch_millis);
CREATE UNIQUE INDEX uq_build_release_running ON build_release_batch (tenant_id, running_run_id);

-- ---- triggers on build_release: V57 (2), V58 (3), V59 (1) ----
CREATE TRIGGER trg_build_release_run_insert BEFORE INSERT ON build_release
WHEN NOT EXISTS (
    SELECT 1 FROM build_run WHERE tenant_id = NEW.tenant_id AND id = NEW.run_id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release.run_id points at no build_run row');
END;

CREATE TRIGGER trg_build_release_run_update BEFORE UPDATE OF run_id ON build_release
WHEN NOT EXISTS (
    SELECT 1 FROM build_run WHERE tenant_id = NEW.tenant_id AND id = NEW.run_id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release.run_id points at no build_run row');
END;

CREATE TRIGGER trg_build_release_batch_required BEFORE INSERT ON build_release
WHEN NEW.batch_id IS NULL
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release.batch_id is required');
END;

CREATE TRIGGER trg_build_release_batch_insert BEFORE INSERT ON build_release
WHEN NEW.batch_id IS NOT NULL AND NOT EXISTS (
    SELECT 1 FROM build_release_batch WHERE tenant_id = NEW.tenant_id AND id = NEW.batch_id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release.batch_id points at no batch row');
END;

CREATE TRIGGER trg_build_release_batch_update BEFORE UPDATE OF batch_id ON build_release
WHEN NEW.batch_id IS NOT NULL AND NOT EXISTS (
    SELECT 1 FROM build_release_batch WHERE tenant_id = NEW.tenant_id AND id = NEW.batch_id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release.batch_id points at no batch row');
END;

CREATE TRIGGER trg_build_release_step_target_delete BEFORE DELETE ON build_release
WHEN EXISTS (
    SELECT 1 FROM build_release_step WHERE tenant_id = OLD.tenant_id AND target_id = OLD.id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release_step rows still name this target');
END;

-- ---- triggers on build_release_batch: V58 (3), V59 (1) ----
CREATE TRIGGER trg_build_release_batch_run_insert BEFORE INSERT ON build_release_batch
WHEN NOT EXISTS (
    SELECT 1 FROM build_run WHERE tenant_id = NEW.tenant_id AND id = NEW.run_id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release_batch.run_id points at no build_run row');
END;

CREATE TRIGGER trg_build_release_batch_run_update BEFORE UPDATE OF run_id ON build_release_batch
WHEN NOT EXISTS (
    SELECT 1 FROM build_run WHERE tenant_id = NEW.tenant_id AND id = NEW.run_id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release_batch.run_id points at no build_run row');
END;

CREATE TRIGGER trg_build_release_batch_delete BEFORE DELETE ON build_release_batch
WHEN EXISTS (
    SELECT 1 FROM build_release WHERE tenant_id = OLD.tenant_id AND batch_id = OLD.id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release rows still name this batch');
END;

CREATE TRIGGER trg_build_release_batch_step_delete BEFORE DELETE ON build_release_batch
WHEN EXISTS (
    SELECT 1 FROM build_release_step WHERE tenant_id = OLD.tenant_id AND batch_id = OLD.id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release_step rows still name this batch');
END;

-- ---- triggers on other tables that read the rebuilt ones ----
CREATE TRIGGER trg_build_run_release_delete BEFORE DELETE ON build_run
WHEN EXISTS (
    SELECT 1 FROM build_release WHERE tenant_id = OLD.tenant_id AND run_id = OLD.id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release rows still name this build_run');
END;

CREATE TRIGGER trg_build_run_release_batch_delete BEFORE DELETE ON build_run
WHEN EXISTS (
    SELECT 1 FROM build_release_batch WHERE tenant_id = OLD.tenant_id AND run_id = OLD.id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release_batch rows still name this build_run');
END;

CREATE TRIGGER trg_build_release_step_batch_insert BEFORE INSERT ON build_release_step
WHEN NOT EXISTS (
    SELECT 1 FROM build_release_batch WHERE tenant_id = NEW.tenant_id AND id = NEW.batch_id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release_step.batch_id points at no batch row');
END;

CREATE TRIGGER trg_build_release_step_target_insert BEFORE INSERT ON build_release_step
WHEN NEW.target_id IS NOT NULL AND NOT EXISTS (
    SELECT 1 FROM build_release WHERE tenant_id = NEW.tenant_id AND id = NEW.target_id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release_step.target_id points at no target row');
END;

-- audit verb (exact V85 spelling)
INSERT INTO audit_action (code) VALUES ('build.release.cancel');
