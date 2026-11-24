-- V58: one row per release request, with the per-target rows V57 already wrote hanging under it (roadmap M8-1,
-- T238). The batch is the user's "release": it names the run, the shared pre/post scripts and the request, and
-- carries the aggregate the console shows (target count, succeeded, failed, delivered bytes).
--
-- The running claim moves here. V57 held it on every target row through running_run_id, which allowed exactly
-- one running release per run; a multi-target release needs one claim for the batch while several target rows
-- run at once. The old index is dropped and the same name is declared on this table, so the schema fact "one
-- running release per run" survives the move.
--
-- Existing rows become one-target batches: every V57 row is copied into build_release_batch with id = row id,
-- its counts inferred from its terminal, and batch_id written back onto the row. running_run_id on the child is
-- cleared because the claim now belongs to the batch; new child rows always write NULL there.
--
-- partial is the fourth state: some targets succeeded and some failed. It exists on the batch only; a target row
-- is running, succeeded or failed.

CREATE TABLE build_release_batch (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    config_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    run_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    running_run_id VARCHAR(36) NULL COLLATE utf8mb4_bin,
    status VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    target_count INTEGER NOT NULL DEFAULT 0,
    succeeded_count INTEGER NOT NULL DEFAULT 0,
    failed_count INTEGER NOT NULL DEFAULT 0,
    pre_script_id VARCHAR(36) NULL COLLATE utf8mb4_bin,
    post_script_id VARCHAR(36) NULL COLLATE utf8mb4_bin,
    requested_by VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    requested_at_epoch_millis BIGINT NOT NULL,
    finished_at_epoch_millis BIGINT NULL,
    artifact_count INTEGER NOT NULL DEFAULT 0,
    artifact_bytes BIGINT NOT NULL DEFAULT 0,
    failure_reason VARCHAR(64) NULL COLLATE utf8mb4_bin,
    failure_detail VARCHAR(256) NULL COLLATE utf8mb4_bin,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_build_release_batch_status
        CHECK (status IN ('RUNNING', 'SUCCEEDED', 'PARTIAL', 'FAILED')),
    CONSTRAINT ck_build_release_batch_counts
        CHECK (target_count >= 0 AND succeeded_count >= 0 AND failed_count >= 0
               AND succeeded_count + failed_count <= target_count),
    CONSTRAINT fk_build_release_batch_run FOREIGN KEY (tenant_id, run_id)
        REFERENCES build_run (tenant_id, id) ON DELETE RESTRICT
);

ALTER TABLE build_release ADD COLUMN batch_id VARCHAR(36) NULL COLLATE utf8mb4_bin;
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

-- The old claim was one row per run on the child; the batch now owns it. MySQL index names are per table, but
-- the name is kept so the constraint inventory reads the same rule in both dialects.
DROP INDEX uq_build_release_running ON build_release;
CREATE UNIQUE INDEX uq_build_release_running ON build_release_batch (tenant_id, running_run_id);
CREATE INDEX idx_build_release_batch_run ON build_release_batch (tenant_id, run_id, requested_at_epoch_millis);
CREATE INDEX idx_build_release_batch ON build_release (tenant_id, batch_id);
CREATE UNIQUE INDEX uq_build_release_target
    ON build_release (tenant_id, batch_id, target_agent_id, root_id, target_path);

ALTER TABLE build_release ADD CONSTRAINT ck_build_release_batch_required CHECK (batch_id IS NOT NULL);
ALTER TABLE build_release ADD CONSTRAINT fk_build_release_batch FOREIGN KEY (tenant_id, batch_id)
    REFERENCES build_release_batch (tenant_id, id) ON DELETE RESTRICT;
