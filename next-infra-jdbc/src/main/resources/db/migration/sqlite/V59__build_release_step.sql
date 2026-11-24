-- V59: the structured step log of a release batch (roadmap M8-3, T241). The MySQL half states the same
-- table, keys and index; this half explains the shape SQLite forces.
--
-- SQLite enforces a declared key only on a connection that set PRAGMA foreign_keys=ON, so the triggers
-- below are the part every connection gets: a step must name a batch and (when it names one) a target that
-- exist, and neither a batch nor a target may be deleted while steps still point at it. The declared keys
-- are the relational statement of the same rules.
--
-- seq is INTEGER PRIMARY KEY AUTOINCREMENT: the cursor the console reads with. Steps are insert-only, so
-- there is no update trigger - the only writes are the rows the orchestrator appends.
--
-- PULL rows carry no target because the artifact is pulled from the runner once and then pushed to every
-- target; the other kinds belong to one target row. A step is written when it ends, never when it starts.

CREATE TABLE build_release_step (
    seq INTEGER PRIMARY KEY AUTOINCREMENT,
    tenant_id VARCHAR(36) NOT NULL,
    batch_id VARCHAR(36) NOT NULL,
    target_id VARCHAR(36) NULL,
    step VARCHAR(16) NOT NULL,
    status VARCHAR(16) NOT NULL,
    detail VARCHAR(256) NULL,
    occurred_at_epoch_millis BIGINT NOT NULL,
    CONSTRAINT ck_build_release_step_kind
        CHECK (step IN ('PRE_SCRIPT', 'PULL', 'PUSH', 'POST_SCRIPT', 'FINISH')),
    CONSTRAINT ck_build_release_step_status
        CHECK (status IN ('SUCCEEDED', 'FAILED', 'SKIPPED')),
    CONSTRAINT fk_build_release_step_batch FOREIGN KEY (tenant_id, batch_id)
        REFERENCES build_release_batch (tenant_id, id),
    CONSTRAINT fk_build_release_step_target FOREIGN KEY (tenant_id, target_id)
        REFERENCES build_release (tenant_id, id)
);

CREATE INDEX idx_build_release_step_batch ON build_release_step (tenant_id, batch_id, seq);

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

CREATE TRIGGER trg_build_release_batch_step_delete BEFORE DELETE ON build_release_batch
WHEN EXISTS (
    SELECT 1 FROM build_release_step WHERE tenant_id = OLD.tenant_id AND batch_id = OLD.id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release_step rows still name this batch');
END;

CREATE TRIGGER trg_build_release_step_target_delete BEFORE DELETE ON build_release
WHEN EXISTS (
    SELECT 1 FROM build_release_step WHERE tenant_id = OLD.tenant_id AND target_id = OLD.id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release_step rows still name this target');
END;
