-- V59: the structured step log of a release batch (roadmap M8-3, T241).
--
-- One row per ended step: which target, which named point, how it ended, and when. PULL rows carry no
-- target because the artifact is pulled from the runner once and then pushed to every target; the other
-- kinds belong to one target row. A step is written when it ends, never when it starts.
--
-- seq is the cursor the console reads with. It is an auto-increment here rather than a per-batch counter
-- in Java because targets run concurrently: a shared counter would need a lock for a number nobody but
-- the reader uses, while the engine already hands out a stable order under its own lock.
--
-- detail is bounded prose (a script's exit code and output digests/byte counts, an artifact's name and
-- size). Output text is deliberately not here: that needs a streaming channel of its own.
--
-- The batch and target keys are held by the engine: a step without its batch or target is a line nobody
-- can place. Deletion is restricted for the same reason the other history tables restrict it.

CREATE TABLE build_release_step (
    seq BIGINT NOT NULL AUTO_INCREMENT,
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    batch_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    target_id VARCHAR(36) NULL COLLATE utf8mb4_bin,
    step VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    status VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    detail VARCHAR(256) NULL COLLATE utf8mb4_bin,
    occurred_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (seq),
    CONSTRAINT ck_build_release_step_kind
        CHECK (step IN ('PRE_SCRIPT', 'PULL', 'PUSH', 'POST_SCRIPT', 'FINISH')),
    CONSTRAINT ck_build_release_step_status
        CHECK (status IN ('SUCCEEDED', 'FAILED', 'SKIPPED')),
    CONSTRAINT fk_build_release_step_batch FOREIGN KEY (tenant_id, batch_id)
        REFERENCES build_release_batch (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_build_release_step_target FOREIGN KEY (tenant_id, target_id)
        REFERENCES build_release (tenant_id, id) ON DELETE RESTRICT
);

CREATE INDEX idx_build_release_step_batch ON build_release_step (tenant_id, batch_id, seq);
