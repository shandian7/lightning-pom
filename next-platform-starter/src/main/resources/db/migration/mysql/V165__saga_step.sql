-- V165: the cross-service saga ledger. One row per attempted forward or compensating step, keyed by
-- (saga, step) so a replay after a crash cannot append a second copy of the same attempt.
CREATE TABLE saga_step (
    saga_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    step INTEGER NOT NULL,
    operation VARCHAR(128) NOT NULL COLLATE utf8mb4_bin,
    state VARCHAR(32) NOT NULL COLLATE utf8mb4_bin,
    at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (saga_id, step)
);
CREATE INDEX idx_saga_step_saga ON saga_step (saga_id, step);
