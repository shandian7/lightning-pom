-- V129: v2 graph runs, aggregate/attempt rows, retries, queues and lineage.

ALTER TABLE pipeline_run
    ADD COLUMN parent_run_id VARCHAR(36) NULL COLLATE utf8mb4_bin,
    ADD COLUMN root_run_id VARCHAR(36) NULL COLLATE utf8mb4_bin,
    ADD COLUMN parent_stage_run_id VARCHAR(36) NULL COLLATE utf8mb4_bin,
    ADD COLUMN call_depth INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN chain_depth INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN chain_trigger_id VARCHAR(36) NULL COLLATE utf8mb4_bin,
    ADD COLUMN parameters_json LONGTEXT NOT NULL DEFAULT ('{}'),
    ADD COLUMN outputs_json LONGTEXT NOT NULL DEFAULT ('{}'),
    ADD COLUMN concurrency_key VARCHAR(128) NULL COLLATE utf8mb4_bin,
    ADD COLUMN queue_state VARCHAR(16) NULL COLLATE utf8mb4_bin,
    ADD COLUMN priority INTEGER NOT NULL DEFAULT 5,
    ADD COLUMN queued_at_epoch_millis BIGINT NULL,
    ADD COLUMN queue_expires_at_epoch_millis BIGINT NULL,
    ADD COLUMN chain_enqueued_at_epoch_millis BIGINT NULL,
    ADD COLUMN definition_revision INTEGER NULL,
    ADD COLUMN definition_format_version INTEGER NOT NULL DEFAULT 1,
    ADD COLUMN execution_mode VARCHAR(16) NOT NULL DEFAULT 'EXECUTE';

ALTER TABLE pipeline_stage_run
    ADD COLUMN instance_key VARCHAR(128) NOT NULL DEFAULT '',
    ADD COLUMN instance_index INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN matrix_values_json LONGTEXT NOT NULL DEFAULT ('{}'),
    ADD COLUMN max_attempts INTEGER NOT NULL DEFAULT 1,
    ADD COLUMN current_attempt INTEGER NOT NULL DEFAULT 1,
    ADD COLUMN next_retry_at_epoch_millis BIGINT NULL,
    ADD COLUMN last_failure_code VARCHAR(64) NULL COLLATE utf8mb4_bin,
    ADD COLUMN row_role VARCHAR(16) NOT NULL DEFAULT 'ATTEMPT',
    ADD COLUMN aggregate_stage_run_id VARCHAR(36) NULL COLLATE utf8mb4_bin,
    ADD COLUMN parent_stage_run_id VARCHAR(36) NULL COLLATE utf8mb4_bin,
    ADD COLUMN sub_run_id VARCHAR(36) NULL COLLATE utf8mb4_bin,
    ADD COLUMN condition_result VARCHAR(16) NULL COLLATE utf8mb4_bin,
    ADD COLUMN join_result VARCHAR(16) NULL COLLATE utf8mb4_bin,
    ADD COLUMN outputs_json LONGTEXT NOT NULL DEFAULT ('{}'),
    ADD COLUMN concurrency_key VARCHAR(128) NULL COLLATE utf8mb4_bin,
    ADD COLUMN queue_state VARCHAR(16) NULL COLLATE utf8mb4_bin,
    ADD COLUMN priority INTEGER NOT NULL DEFAULT 5,
    ADD COLUMN queued_at_epoch_millis BIGINT NULL,
    ADD COLUMN queue_expires_at_epoch_millis BIGINT NULL,
    ADD COLUMN claim_token VARCHAR(64) NULL COLLATE utf8mb4_bin,
    ADD COLUMN claim_expires_at_epoch_millis BIGINT NULL,
    ADD COLUMN aggregate_slot TINYINT GENERATED ALWAYS AS
        (CASE WHEN row_role = 'AGGREGATE' THEN 1 ELSE NULL END) VIRTUAL;

ALTER TABLE pipeline_stage_log_chunk ADD COLUMN attempt INTEGER NOT NULL DEFAULT 1;
ALTER TABLE pipeline_artifact_index ADD COLUMN attempt INTEGER NOT NULL DEFAULT 1;

ALTER TABLE pipeline_stage_log_chunk DROP INDEX uq_pipeline_log_seq;
CREATE UNIQUE INDEX uq_pipeline_log_seq
    ON pipeline_stage_log_chunk (tenant_id, stage_run_id, attempt, seq_start);
ALTER TABLE pipeline_artifact_index DROP FOREIGN KEY fk_pipeline_artifact_stage;
ALTER TABLE pipeline_stage_upstream_artifact DROP FOREIGN KEY fk_pipeline_upstream_artifact;
ALTER TABLE pipeline_artifact_index DROP INDEX uq_pipeline_artifact_root;
CREATE UNIQUE INDEX uq_pipeline_artifact_root
    ON pipeline_artifact_index (tenant_id, stage_run_id, attempt, artifact_root);
ALTER TABLE pipeline_artifact_index
    ADD CONSTRAINT fk_pipeline_artifact_stage FOREIGN KEY (tenant_id, stage_run_id)
    REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE CASCADE;
ALTER TABLE pipeline_stage_upstream_artifact
    ADD CONSTRAINT fk_pipeline_upstream_artifact FOREIGN KEY (tenant_id, artifact_index_id)
    REFERENCES pipeline_artifact_index (tenant_id, id) ON DELETE CASCADE;

ALTER TABLE pipeline_run DROP INDEX uq_pipeline_run_active;
ALTER TABLE pipeline_run DROP COLUMN active_slot;
ALTER TABLE pipeline_run
    ADD COLUMN active_slot TINYINT GENERATED ALWAYS AS
        (CASE
            WHEN definition_format_version = 1 AND status IN ('QUEUED','RUNNING','PAUSED') THEN 1
            WHEN definition_format_version = 2 AND status IN ('RUNNING','PAUSED','CANCELLING') THEN 1
            ELSE NULL END) VIRTUAL,
    ADD COLUMN v1_active_slot TINYINT GENERATED ALWAYS AS
        (CASE WHEN definition_format_version = 1 AND status IN ('QUEUED','RUNNING','PAUSED') THEN 1 ELSE NULL END) VIRTUAL;

ALTER TABLE pipeline_run
    DROP CHECK ck_pipeline_run_status,
    DROP CHECK ck_pipeline_run_trigger,
    DROP CHECK ck_pipeline_run_terminal,
    DROP CHECK ck_pipeline_run_lease;
ALTER TABLE pipeline_run
    ADD CONSTRAINT ck_pipeline_run_status CHECK (status IN ('QUEUED','RUNNING','PAUSED','CANCELLING','SUCCEEDED','FAILED','CANCELLED','PARTIAL','ABNORMAL'));
ALTER TABLE pipeline_run
    ADD CONSTRAINT ck_pipeline_run_trigger CHECK (trigger_source IN ('MANUAL','CRON','HOOK','RERUN','CHAIN','PIPELINE','API'));
ALTER TABLE pipeline_run
    ADD CONSTRAINT ck_pipeline_run_terminal CHECK
        (status IN ('QUEUED','RUNNING','PAUSED','CANCELLING') OR ended_at_epoch_millis IS NOT NULL);
ALTER TABLE pipeline_run
    ADD CONSTRAINT ck_pipeline_run_lease CHECK
        (status IN ('QUEUED','RUNNING','PAUSED','CANCELLING') OR lease_expires_at_epoch_millis IS NULL);
ALTER TABLE pipeline_run
    ADD CONSTRAINT ck_pipeline_run_concurrency CHECK
        (definition_format_version = 1 OR concurrency_key IS NOT NULL);
ALTER TABLE pipeline_run
    ADD CONSTRAINT ck_pipeline_run_queue CHECK
        (queue_state IS NULL OR queue_state IN ('WAITING','ADMITTED','EXPIRED','CANCELLED'));
ALTER TABLE pipeline_run
    ADD CONSTRAINT ck_pipeline_run_execution_mode CHECK (execution_mode IN ('EXECUTE','DRY_RUN'));
ALTER TABLE pipeline_run
    ADD CONSTRAINT fk_pipeline_run_parent FOREIGN KEY (tenant_id, parent_run_id)
        REFERENCES pipeline_run (tenant_id, id) ON DELETE RESTRICT;
ALTER TABLE pipeline_run
    ADD CONSTRAINT fk_pipeline_run_root FOREIGN KEY (tenant_id, root_run_id)
        REFERENCES pipeline_run (tenant_id, id) ON DELETE RESTRICT;
ALTER TABLE pipeline_run
    ADD CONSTRAINT fk_pipeline_run_parent_stage FOREIGN KEY (tenant_id, parent_stage_run_id)
        REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE RESTRICT;
CREATE UNIQUE INDEX uq_pipeline_run_active ON pipeline_run (tenant_id, definition_id, v1_active_slot);
CREATE UNIQUE INDEX uq_pipeline_run_key_active ON pipeline_run (tenant_id, concurrency_key, active_slot);

ALTER TABLE pipeline_stage_run
    DROP INDEX uq_pipeline_stage_attempt,
    DROP CHECK ck_pipeline_stage_attempt,
    DROP CHECK ck_pipeline_stage_status,
    DROP CHECK ck_pipeline_stage_terminal;
ALTER TABLE pipeline_stage_run
    ADD CONSTRAINT ck_pipeline_stage_status CHECK (status IN ('PENDING','QUEUED','RUNNING','WAITING_APPROVAL','SUCCEEDED','FAILED','SKIPPED','CANCELLED','PARTIAL','ABNORMAL'));
ALTER TABLE pipeline_stage_run
    ADD CONSTRAINT ck_pipeline_stage_attempt CHECK
        ((row_role = 'AGGREGATE' AND attempt = 0) OR (row_role = 'ATTEMPT' AND attempt >= 1));
ALTER TABLE pipeline_stage_run
    ADD CONSTRAINT ck_pipeline_stage_terminal CHECK
        (status IN ('PENDING','QUEUED','RUNNING','WAITING_APPROVAL') OR ended_at_epoch_millis IS NOT NULL);
ALTER TABLE pipeline_stage_run
    ADD CONSTRAINT ck_pipeline_stage_attempts CHECK (max_attempts BETWEEN 1 AND 10 AND current_attempt >= 1);
ALTER TABLE pipeline_stage_run
    ADD CONSTRAINT ck_pipeline_stage_role CHECK (row_role IN ('AGGREGATE','ATTEMPT'));
ALTER TABLE pipeline_stage_run
    ADD CONSTRAINT ck_pipeline_stage_queue CHECK
        (queue_state IS NULL OR queue_state IN ('WAITING','ADMITTED','EXPIRED','CANCELLED'));
ALTER TABLE pipeline_stage_run
    ADD CONSTRAINT fk_pipeline_stage_aggregate FOREIGN KEY (tenant_id, aggregate_stage_run_id)
        REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE RESTRICT;
ALTER TABLE pipeline_stage_run
    ADD CONSTRAINT fk_pipeline_stage_parent FOREIGN KEY (tenant_id, parent_stage_run_id)
        REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE RESTRICT;
CREATE UNIQUE INDEX uq_pipeline_stage_attempt
    ON pipeline_stage_run (tenant_id, run_id, stage_key, instance_key, target_key, attempt);
CREATE UNIQUE INDEX uq_pipeline_stage_aggregate
    ON pipeline_stage_run (tenant_id, run_id, stage_key, instance_key, target_key, aggregate_slot);

CREATE INDEX idx_pipeline_run_queue ON pipeline_run (queue_state, priority, queued_at_epoch_millis);
CREATE INDEX idx_pipeline_run_parent ON pipeline_run (tenant_id, parent_run_id);
CREATE INDEX idx_pipeline_run_root ON pipeline_run (tenant_id, root_run_id);
CREATE INDEX idx_pipeline_stage_instance ON pipeline_stage_run (tenant_id, run_id, stage_key, instance_key);
CREATE INDEX idx_pipeline_stage_parent ON pipeline_stage_run (tenant_id, parent_stage_run_id);
CREATE INDEX idx_pipeline_stage_aggregate ON pipeline_stage_run (tenant_id, aggregate_stage_run_id);
CREATE INDEX idx_pipeline_stage_retry ON pipeline_stage_run (tenant_id, run_id, next_retry_at_epoch_millis);
CREATE INDEX idx_pipeline_stage_queue ON pipeline_stage_run (tenant_id, queue_state, priority, queued_at_epoch_millis);

UPDATE pipeline_run SET chain_enqueued_at_epoch_millis = ended_at_epoch_millis
WHERE status IN ('SUCCEEDED','FAILED','CANCELLED','PARTIAL','ABNORMAL') AND chain_enqueued_at_epoch_millis IS NULL;

INSERT INTO audit_action (code) VALUES ('pipeline.pause');
INSERT INTO audit_action (code) VALUES ('pipeline.resume');
