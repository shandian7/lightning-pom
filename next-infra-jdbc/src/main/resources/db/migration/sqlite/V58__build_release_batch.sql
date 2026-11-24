-- V58: one row per release request, with the per-target rows V57 already wrote hanging under it (roadmap M8-1,
-- T238). The MySQL half states the same tables, columns, keys and indexes; this half explains the shape SQLite
-- forces.
--
-- SQLite cannot add a foreign key to an existing table, so the child's batch reference is held by triggers: an
-- insert or update must name a batch that exists, a batch with children may not be deleted, and a batch must
-- name a run that exists. The declared keys are the relational statement of the same rules for connections with
-- PRAGMA foreign_keys=ON.
--
-- The running claim moves from the child to the batch. V57's unique index allowed exactly one running release
-- per run; a multi-target release needs one claim for the batch while several child rows run at once. The old
-- index is dropped and the same name is declared on build_release_batch.
--
-- Existing rows become one-target batches: every V57 row is copied into build_release_batch with id = row id,
-- its counts inferred from its terminal, and batch_id written back onto the row. running_run_id on the child is
-- cleared because the claim now belongs to the batch; new child rows always write NULL there.
--
-- partial is the fourth state: some targets succeeded and some failed. It exists on the batch only; a target row
-- is running, succeeded or failed.

CREATE TABLE build_release_batch (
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
    CONSTRAINT ck_build_release_batch_status
        CHECK (status IN ('RUNNING', 'SUCCEEDED', 'PARTIAL', 'FAILED')),
    CONSTRAINT ck_build_release_batch_counts
        CHECK (target_count >= 0 AND succeeded_count >= 0 AND failed_count >= 0
               AND succeeded_count + failed_count <= target_count),
    CONSTRAINT fk_build_release_batch_run FOREIGN KEY (tenant_id, run_id)
        REFERENCES build_run (tenant_id, id)
);

ALTER TABLE build_release ADD COLUMN batch_id VARCHAR(36) NULL;
ALTER TABLE build_release ADD COLUMN started_at_epoch_millis BIGINT NULL;
ALTER TABLE build_release ADD COLUMN target_index INTEGER NOT NULL DEFAULT 0;

INSERT INTO build_release_batch (
    tenant_id, id, config_id, run_id, running_run_id, status,
    target_count, succeeded_count, failed_count,
    pre_script_id, post_script_id, requested_by, requested_at_epoch_millis,
    finished_at_epoch_millis, artifact_count, artifact_bytes, failure_reason, failure_detail)
SELECT
    tenant_id, id, config_id, run_id, running_run_id, status,
    1,
    CASE WHEN status = 'SUCCEEDED' THEN 1 ELSE 0 END,
    CASE WHEN status = 'FAILED' THEN 1 ELSE 0 END,
    pre_script_id, post_script_id, requested_by, requested_at_epoch_millis,
    finished_at_epoch_millis, artifact_count, artifact_bytes, failure_reason, failure_detail
FROM build_release;

UPDATE build_release SET batch_id = id, running_run_id = NULL;

DROP INDEX uq_build_release_running;
CREATE UNIQUE INDEX uq_build_release_running ON build_release_batch (tenant_id, running_run_id);
CREATE INDEX idx_build_release_batch_run ON build_release_batch (tenant_id, run_id, requested_at_epoch_millis);
CREATE INDEX idx_build_release_batch ON build_release (tenant_id, batch_id);
CREATE UNIQUE INDEX uq_build_release_target
    ON build_release (tenant_id, batch_id, target_agent_id, root_id, target_path);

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

CREATE TRIGGER trg_build_run_release_batch_delete BEFORE DELETE ON build_run
WHEN EXISTS (
    SELECT 1 FROM build_release_batch WHERE tenant_id = OLD.tenant_id AND run_id = OLD.id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release_batch rows still name this build_run');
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

CREATE TRIGGER trg_build_release_batch_delete BEFORE DELETE ON build_release_batch
WHEN EXISTS (
    SELECT 1 FROM build_release WHERE tenant_id = OLD.tenant_id AND batch_id = OLD.id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release rows still name this batch');
END;
