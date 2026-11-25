-- V117: durable cancellation correlation. A frame being sent is not proof that a process tree exited.

ALTER TABLE build_run ADD COLUMN cancel_requested_at_epoch_millis BIGINT NULL;
ALTER TABLE build_run ADD COLUMN cancel_deadline_at_epoch_millis BIGINT NULL;
ALTER TABLE build_run ADD COLUMN cancel_ack_token VARCHAR(64) NULL COLLATE utf8mb4_bin;
ALTER TABLE build_run ADD COLUMN cancel_ack_at_epoch_millis BIGINT NULL;
ALTER TABLE build_run ADD COLUMN cancel_ack_result VARCHAR(32) NULL COLLATE utf8mb4_bin;

CREATE INDEX idx_build_run_cancel_due
    ON build_run (status, cancel_deadline_at_epoch_millis);

ALTER TABLE command_abort ADD COLUMN run_id VARCHAR(36) NULL COLLATE utf8mb4_bin;
ALTER TABLE command_abort ADD COLUMN stage_run_id VARCHAR(36) NULL COLLATE utf8mb4_bin;
ALTER TABLE command_abort ADD COLUMN attempt INTEGER NOT NULL DEFAULT 1;
ALTER TABLE command_abort ADD COLUMN ack_token VARCHAR(64) NULL COLLATE utf8mb4_bin;
ALTER TABLE command_abort ADD COLUMN ack_required INTEGER NOT NULL DEFAULT 0;
