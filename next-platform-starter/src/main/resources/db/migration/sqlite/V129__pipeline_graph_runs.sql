-- V129: v2 graph runs, aggregate/attempt rows, retries, queues and lineage.
-- SQLite rebuilds the two parent tables and their children so foreign keys and history remain intact.

CREATE TABLE pipeline_run_v129_backup AS SELECT * FROM pipeline_run;
CREATE TABLE pipeline_stage_run_v129_backup AS SELECT * FROM pipeline_stage_run;
CREATE TABLE pipeline_artifact_index_v129_backup AS SELECT * FROM pipeline_artifact_index;
CREATE TABLE pipeline_stage_log_chunk_v129_backup AS SELECT * FROM pipeline_stage_log_chunk;
CREATE TABLE pipeline_notification_delivery_v129_backup AS SELECT * FROM pipeline_notification_delivery;
CREATE TABLE pipeline_approval_v129_backup AS SELECT * FROM pipeline_approval;
CREATE TABLE pipeline_stage_upstream_artifact_v129_backup AS SELECT * FROM pipeline_stage_upstream_artifact;

DROP TRIGGER IF EXISTS trg_pipeline_stage_definition_history_detach;
DROP TABLE pipeline_stage_upstream_artifact;
DROP TABLE pipeline_approval;
DROP TABLE pipeline_notification_delivery;
DROP TABLE pipeline_stage_log_chunk;
DROP TABLE pipeline_artifact_index;
DROP TABLE pipeline_stage_run;
DROP TABLE pipeline_run;

CREATE TABLE pipeline_run (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    definition_id VARCHAR(36) NOT NULL,
    definition_version INTEGER NOT NULL,
    definition_snapshot_json TEXT NOT NULL,
    run_no BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL,
    trigger_source VARCHAR(16) NOT NULL,
    triggered_by VARCHAR(64) NOT NULL,
    idempotency_key VARCHAR(128),
    rerun_of VARCHAR(36),
    cancel_requested_at_epoch_millis BIGINT,
    cancel_deadline_at_epoch_millis BIGINT,
    started_at_epoch_millis BIGINT,
    ended_at_epoch_millis BIGINT,
    error_code VARCHAR(64),
    error_message VARCHAR(512),
    lease_owner_instance_id VARCHAR(64),
    lease_expires_at_epoch_millis BIGINT,
    heartbeat_at_epoch_millis BIGINT,
    fencing_token BIGINT NOT NULL DEFAULT 0,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    parent_run_id VARCHAR(36),
    root_run_id VARCHAR(36),
    parent_stage_run_id VARCHAR(36),
    call_depth INTEGER NOT NULL DEFAULT 0,
    chain_depth INTEGER NOT NULL DEFAULT 0,
    chain_trigger_id VARCHAR(36),
    parameters_json TEXT NOT NULL DEFAULT '{}',
    outputs_json TEXT NOT NULL DEFAULT '{}',
    concurrency_key VARCHAR(128),
    queue_state VARCHAR(16),
    priority INTEGER NOT NULL DEFAULT 5,
    queued_at_epoch_millis BIGINT,
    queue_expires_at_epoch_millis BIGINT,
    chain_enqueued_at_epoch_millis BIGINT,
    definition_revision INTEGER,
    definition_format_version INTEGER NOT NULL DEFAULT 1,
    execution_mode VARCHAR(16) NOT NULL DEFAULT 'EXECUTE',
    active_slot INTEGER GENERATED ALWAYS AS
        (CASE
            WHEN definition_format_version = 1 AND status IN ('QUEUED','RUNNING','PAUSED') THEN 1
            WHEN definition_format_version = 2 AND status IN ('RUNNING','PAUSED','CANCELLING') THEN 1
            ELSE NULL END) VIRTUAL,
    v1_active_slot INTEGER GENERATED ALWAYS AS
        (CASE WHEN definition_format_version = 1 AND status IN ('QUEUED','RUNNING','PAUSED') THEN 1 ELSE NULL END) VIRTUAL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_pipeline_run_no UNIQUE (tenant_id, definition_id, run_no),
    CONSTRAINT uq_pipeline_run_idempotency UNIQUE (tenant_id, definition_id, idempotency_key),
    CONSTRAINT fk_pipeline_run_definition FOREIGN KEY (tenant_id, definition_id)
        REFERENCES pipeline_definition (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_pipeline_run_parent FOREIGN KEY (tenant_id, parent_run_id)
        REFERENCES pipeline_run (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_pipeline_run_root FOREIGN KEY (tenant_id, root_run_id)
        REFERENCES pipeline_run (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_pipeline_run_parent_stage FOREIGN KEY (tenant_id, parent_stage_run_id)
        REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT ck_pipeline_run_status CHECK (status IN ('QUEUED','RUNNING','PAUSED','CANCELLING','SUCCEEDED','FAILED','CANCELLED','PARTIAL','ABNORMAL')),
    CONSTRAINT ck_pipeline_run_trigger CHECK (trigger_source IN ('MANUAL','CRON','HOOK','RERUN','CHAIN','PIPELINE','API')),
    CONSTRAINT ck_pipeline_run_terminal CHECK
        (status IN ('QUEUED','RUNNING','PAUSED','CANCELLING') OR ended_at_epoch_millis IS NOT NULL),
    CONSTRAINT ck_pipeline_run_lease CHECK
        (status IN ('QUEUED','RUNNING','PAUSED','CANCELLING') OR lease_expires_at_epoch_millis IS NULL),
    CONSTRAINT ck_pipeline_run_fencing CHECK (fencing_token >= 0),
    CONSTRAINT ck_pipeline_run_concurrency CHECK
        (definition_format_version = 1 OR concurrency_key IS NOT NULL),
    CONSTRAINT ck_pipeline_run_queue CHECK
        (queue_state IS NULL OR queue_state IN ('WAITING','ADMITTED','EXPIRED','CANCELLED')),
    CONSTRAINT ck_pipeline_run_execution_mode CHECK (execution_mode IN ('EXECUTE','DRY_RUN'))
);

CREATE TABLE pipeline_stage_run (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    run_id VARCHAR(36) NOT NULL,
    stage_definition_id VARCHAR(36),
    stage_key VARCHAR(64) NOT NULL,
    attempt INTEGER NOT NULL DEFAULT 1,
    target_key VARCHAR(128) NOT NULL DEFAULT '',
    target_kind VARCHAR(16),
    target_id VARCHAR(36),
    status VARCHAR(24) NOT NULL,
    config_version INTEGER NOT NULL DEFAULT 1,
    config_json TEXT NOT NULL,
    resolved_config_json TEXT NOT NULL,
    upstream_stage_run_id VARCHAR(36),
    build_run_id VARCHAR(36),
    release_batch_id VARCHAR(36),
    script_run_id VARCHAR(36),
    command_run_id VARCHAR(36),
    notification_delivery_id VARCHAR(36),
    runner_id VARCHAR(36),
    log_cursor BIGINT NOT NULL DEFAULT 1,
    log_bytes BIGINT NOT NULL DEFAULT 0,
    build_log_cursor BIGINT NOT NULL DEFAULT 0,
    log_truncated INTEGER NOT NULL DEFAULT 0,
    artifact_count INTEGER NOT NULL DEFAULT 0,
    error_code VARCHAR(64),
    error_message VARCHAR(512),
    reason VARCHAR(64),
    timeout_deadline_at_epoch_millis BIGINT,
    cancel_requested_at_epoch_millis BIGINT,
    cancel_ack_token VARCHAR(64),
    cancel_ack_at_epoch_millis BIGINT,
    cancel_ack_result VARCHAR(24),
    started_at_epoch_millis BIGINT,
    ended_at_epoch_millis BIGINT,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    release_batch_ids_json TEXT,
    instance_key VARCHAR(128) NOT NULL DEFAULT '',
    instance_index INTEGER NOT NULL DEFAULT 0,
    matrix_values_json TEXT NOT NULL DEFAULT '{}',
    max_attempts INTEGER NOT NULL DEFAULT 1,
    current_attempt INTEGER NOT NULL DEFAULT 1,
    next_retry_at_epoch_millis BIGINT,
    last_failure_code VARCHAR(64),
    row_role VARCHAR(16) NOT NULL DEFAULT 'ATTEMPT',
    aggregate_stage_run_id VARCHAR(36),
    parent_stage_run_id VARCHAR(36),
    sub_run_id VARCHAR(36),
    condition_result VARCHAR(16),
    join_result VARCHAR(16),
    outputs_json TEXT NOT NULL DEFAULT '{}',
    concurrency_key VARCHAR(128),
    queue_state VARCHAR(16),
    priority INTEGER NOT NULL DEFAULT 5,
    queued_at_epoch_millis BIGINT,
    queue_expires_at_epoch_millis BIGINT,
    claim_token VARCHAR(64),
    claim_expires_at_epoch_millis BIGINT,
    aggregate_slot INTEGER GENERATED ALWAYS AS
        (CASE WHEN row_role = 'AGGREGATE' THEN 1 ELSE NULL END) VIRTUAL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT fk_pipeline_stage_run FOREIGN KEY (tenant_id, run_id)
        REFERENCES pipeline_run (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_pipeline_stage_run_definition FOREIGN KEY (tenant_id, stage_definition_id)
        REFERENCES pipeline_stage_definition (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_pipeline_stage_aggregate FOREIGN KEY (tenant_id, aggregate_stage_run_id)
        REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_pipeline_stage_parent FOREIGN KEY (tenant_id, parent_stage_run_id)
        REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT ck_pipeline_stage_status CHECK (status IN ('PENDING','QUEUED','RUNNING','WAITING_APPROVAL','SUCCEEDED','FAILED','SKIPPED','CANCELLED','PARTIAL','ABNORMAL')),
    CONSTRAINT ck_pipeline_stage_target CHECK (target_kind IN ('AGENT','RUNNER','CHANNEL')),
    CONSTRAINT ck_pipeline_stage_attempt CHECK
        ((row_role = 'AGGREGATE' AND attempt = 0) OR (row_role = 'ATTEMPT' AND attempt >= 1)),
    CONSTRAINT ck_pipeline_stage_attempts CHECK (max_attempts BETWEEN 1 AND 10 AND current_attempt >= 1),
    CONSTRAINT ck_pipeline_stage_role CHECK (row_role IN ('AGGREGATE','ATTEMPT')),
    CONSTRAINT ck_pipeline_stage_cancel CHECK (cancel_ack_result IN ('PENDING','EXITED','ALREADY_EXITED','NOT_FOUND','UNREACHABLE','TIMEOUT')),
    CONSTRAINT ck_pipeline_stage_terminal CHECK
        (status IN ('PENDING','QUEUED','RUNNING','WAITING_APPROVAL') OR ended_at_epoch_millis IS NOT NULL),
    CONSTRAINT ck_pipeline_stage_queue CHECK
        (queue_state IS NULL OR queue_state IN ('WAITING','ADMITTED','EXPIRED','CANCELLED'))
);

INSERT INTO pipeline_run (
    tenant_id, id, definition_id, definition_version, definition_snapshot_json, run_no, status, trigger_source,
    triggered_by, idempotency_key, rerun_of, cancel_requested_at_epoch_millis, cancel_deadline_at_epoch_millis,
    started_at_epoch_millis, ended_at_epoch_millis, error_code, error_message, lease_owner_instance_id,
    lease_expires_at_epoch_millis, heartbeat_at_epoch_millis, fencing_token, created_at_epoch_millis,
    updated_at_epoch_millis, chain_enqueued_at_epoch_millis)
SELECT tenant_id, id, definition_id, definition_version, definition_snapshot_json, run_no, status, trigger_source,
    triggered_by, idempotency_key, rerun_of, cancel_requested_at_epoch_millis, cancel_deadline_at_epoch_millis,
    started_at_epoch_millis, ended_at_epoch_millis, error_code, error_message, lease_owner_instance_id,
    lease_expires_at_epoch_millis, heartbeat_at_epoch_millis, fencing_token, created_at_epoch_millis,
    updated_at_epoch_millis,
    CASE WHEN status IN ('SUCCEEDED','FAILED','CANCELLED','PARTIAL','ABNORMAL') THEN ended_at_epoch_millis ELSE NULL END
FROM pipeline_run_v129_backup;
CREATE UNIQUE INDEX uq_pipeline_run_active ON pipeline_run (tenant_id, definition_id, v1_active_slot);
CREATE UNIQUE INDEX uq_pipeline_run_key_active ON pipeline_run (tenant_id, concurrency_key, active_slot);

INSERT INTO pipeline_stage_run (
    tenant_id, id, run_id, stage_definition_id, stage_key, attempt, target_key, target_kind, target_id, status,
    config_version, config_json, resolved_config_json, upstream_stage_run_id, build_run_id, release_batch_id,
    script_run_id, command_run_id, notification_delivery_id, runner_id, log_cursor, log_bytes, build_log_cursor,
    log_truncated, artifact_count, error_code, error_message, reason, timeout_deadline_at_epoch_millis,
    cancel_requested_at_epoch_millis, cancel_ack_token, cancel_ack_at_epoch_millis, cancel_ack_result,
    started_at_epoch_millis, ended_at_epoch_millis, created_at_epoch_millis, updated_at_epoch_millis,
    release_batch_ids_json)
SELECT tenant_id, id, run_id, stage_definition_id, stage_key, attempt, target_key, target_kind, target_id, status,
    config_version, config_json, resolved_config_json, upstream_stage_run_id, build_run_id, release_batch_id,
    script_run_id, command_run_id, notification_delivery_id, runner_id, log_cursor, log_bytes, build_log_cursor,
    log_truncated, artifact_count, error_code, error_message, reason, timeout_deadline_at_epoch_millis,
    cancel_requested_at_epoch_millis, cancel_ack_token, cancel_ack_at_epoch_millis, cancel_ack_result,
    started_at_epoch_millis, ended_at_epoch_millis, created_at_epoch_millis, updated_at_epoch_millis,
    release_batch_ids_json
FROM pipeline_stage_run_v129_backup;
CREATE UNIQUE INDEX uq_pipeline_stage_attempt
    ON pipeline_stage_run (tenant_id, run_id, stage_key, instance_key, target_key, attempt);
CREATE UNIQUE INDEX uq_pipeline_stage_aggregate
    ON pipeline_stage_run (tenant_id, run_id, stage_key, instance_key, target_key, aggregate_slot);

CREATE TABLE pipeline_artifact_index (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    run_id VARCHAR(36) NOT NULL,
    stage_run_id VARCHAR(36) NOT NULL,
    build_run_id VARCHAR(36) NOT NULL,
    config_id VARCHAR(36) NOT NULL,
    build_no BIGINT NOT NULL,
    runner_id VARCHAR(36) NOT NULL,
    artifact_root VARCHAR(512) NOT NULL,
    manifest_path VARCHAR(512) NOT NULL,
    manifest_sha256 VARCHAR(64) NOT NULL,
    file_count INTEGER NOT NULL,
    total_bytes BIGINT NOT NULL,
    expires_at_epoch_millis BIGINT,
    created_at_epoch_millis BIGINT NOT NULL,
    attempt INTEGER NOT NULL DEFAULT 1,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT fk_pipeline_artifact_run FOREIGN KEY (tenant_id, run_id)
        REFERENCES pipeline_run (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_pipeline_artifact_stage FOREIGN KEY (tenant_id, stage_run_id)
        REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_pipeline_artifact_counts CHECK (file_count >= 0 AND total_bytes >= 0)
);
INSERT INTO pipeline_artifact_index SELECT *, 1 FROM pipeline_artifact_index_v129_backup;
CREATE UNIQUE INDEX uq_pipeline_artifact_root
    ON pipeline_artifact_index (tenant_id, stage_run_id, attempt, artifact_root);
CREATE INDEX idx_pipeline_artifact_run ON pipeline_artifact_index (tenant_id, run_id);

CREATE TABLE pipeline_stage_log_chunk (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    run_id VARCHAR(36) NOT NULL,
    stage_run_id VARCHAR(36) NOT NULL,
    seq_start BIGINT NOT NULL,
    seq_end BIGINT NOT NULL,
    encoding VARCHAR(16) NOT NULL DEFAULT 'IDENTITY',
    content TEXT NOT NULL,
    bytes BIGINT NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    attempt INTEGER NOT NULL DEFAULT 1,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT fk_pipeline_log_run FOREIGN KEY (tenant_id, run_id)
        REFERENCES pipeline_run (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_pipeline_log_stage FOREIGN KEY (tenant_id, stage_run_id)
        REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_pipeline_log_sequence CHECK (seq_start >= 1 AND seq_end >= seq_start),
    CONSTRAINT ck_pipeline_log_encoding CHECK (encoding IN ('IDENTITY','GZIP')),
    CONSTRAINT ck_pipeline_log_bytes CHECK (bytes >= 0)
);
INSERT INTO pipeline_stage_log_chunk SELECT *, 1 FROM pipeline_stage_log_chunk_v129_backup;
CREATE UNIQUE INDEX uq_pipeline_log_seq
    ON pipeline_stage_log_chunk (tenant_id, stage_run_id, attempt, seq_start);
CREATE INDEX idx_pipeline_log_cursor ON pipeline_stage_log_chunk (tenant_id, stage_run_id, seq_start);
CREATE INDEX idx_pipeline_log_retention ON pipeline_stage_log_chunk (created_at_epoch_millis);

CREATE TABLE pipeline_notification_delivery (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    stage_run_id VARCHAR(36) NOT NULL,
    channel_id VARCHAR(36) NOT NULL,
    status VARCHAR(16) NOT NULL,
    attempts INTEGER NOT NULL DEFAULT 0,
    next_attempt_at_epoch_millis BIGINT,
    last_attempt_at_epoch_millis BIGINT,
    last_error VARCHAR(400),
    created_at_epoch_millis BIGINT NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    send_started_at_epoch_millis BIGINT,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_pipeline_notification_stage UNIQUE (tenant_id, stage_run_id),
    CONSTRAINT fk_pipeline_notification_stage FOREIGN KEY (tenant_id, stage_run_id)
        REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_pipeline_notification_status CHECK (status IN ('PENDING','SENT','DEAD','CANCELLED')),
    CONSTRAINT ck_pipeline_notification_attempts CHECK (attempts >= 0)
);
INSERT INTO pipeline_notification_delivery SELECT * FROM pipeline_notification_delivery_v129_backup;
CREATE INDEX idx_pipeline_notification_due ON pipeline_notification_delivery (status, next_attempt_at_epoch_millis);

CREATE TABLE pipeline_approval (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    stage_run_id VARCHAR(36) NOT NULL,
    status VARCHAR(16) NOT NULL,
    requested_at_epoch_millis BIGINT NOT NULL,
    deadline_at_epoch_millis BIGINT NOT NULL,
    approver_ids_json TEXT NOT NULL,
    decided_at_epoch_millis BIGINT,
    decided_by VARCHAR(64),
    comment VARCHAR(512),
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_pipeline_approval_stage UNIQUE (tenant_id, stage_run_id),
    CONSTRAINT fk_pipeline_approval_stage FOREIGN KEY (tenant_id, stage_run_id)
        REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_pipeline_approval_status CHECK (status IN ('PENDING','APPROVED','REJECTED','TIMED_OUT')),
    CONSTRAINT ck_pipeline_approval_decided CHECK
        (status = 'PENDING' OR (decided_at_epoch_millis IS NOT NULL AND decided_by IS NOT NULL))
);
INSERT INTO pipeline_approval SELECT * FROM pipeline_approval_v129_backup;
CREATE INDEX idx_pipeline_approval_due ON pipeline_approval (status, deadline_at_epoch_millis);

CREATE TABLE pipeline_stage_upstream_artifact (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    run_id VARCHAR(36) NOT NULL,
    stage_run_id VARCHAR(36) NOT NULL,
    upstream_stage_run_id VARCHAR(36) NOT NULL,
    artifact_index_id VARCHAR(36) NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_pipeline_upstream_stage UNIQUE (tenant_id, stage_run_id, upstream_stage_run_id),
    CONSTRAINT fk_pipeline_upstream_run FOREIGN KEY (tenant_id, run_id)
        REFERENCES pipeline_run (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_pipeline_upstream_stage FOREIGN KEY (tenant_id, stage_run_id)
        REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_pipeline_upstream_source FOREIGN KEY (tenant_id, upstream_stage_run_id)
        REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_pipeline_upstream_artifact FOREIGN KEY (tenant_id, artifact_index_id)
        REFERENCES pipeline_artifact_index (tenant_id, id) ON DELETE CASCADE
);
INSERT INTO pipeline_stage_upstream_artifact SELECT * FROM pipeline_stage_upstream_artifact_v129_backup;
CREATE INDEX idx_pipeline_upstream_run ON pipeline_stage_upstream_artifact (tenant_id, run_id);

CREATE INDEX idx_pipeline_run_history ON pipeline_run (tenant_id, definition_id, run_no DESC);
CREATE INDEX idx_pipeline_run_lease ON pipeline_run (status, lease_expires_at_epoch_millis);
CREATE INDEX idx_pipeline_run_queue ON pipeline_run (queue_state, priority, queued_at_epoch_millis);
CREATE INDEX idx_pipeline_run_parent ON pipeline_run (tenant_id, parent_run_id);
CREATE INDEX idx_pipeline_run_root ON pipeline_run (tenant_id, root_run_id);
CREATE INDEX idx_pipeline_stage_run_order ON pipeline_stage_run (tenant_id, run_id, id);
CREATE INDEX idx_pipeline_stage_timeout ON pipeline_stage_run (status, timeout_deadline_at_epoch_millis);
CREATE INDEX idx_pipeline_stage_instance ON pipeline_stage_run (tenant_id, run_id, stage_key, instance_key);
CREATE INDEX idx_pipeline_stage_parent ON pipeline_stage_run (tenant_id, parent_stage_run_id);
CREATE INDEX idx_pipeline_stage_aggregate ON pipeline_stage_run (tenant_id, aggregate_stage_run_id);
CREATE INDEX idx_pipeline_stage_retry ON pipeline_stage_run (tenant_id, run_id, next_retry_at_epoch_millis);
CREATE INDEX idx_pipeline_stage_queue ON pipeline_stage_run (tenant_id, queue_state, priority, queued_at_epoch_millis);

CREATE TRIGGER trg_pipeline_stage_definition_history_detach
BEFORE DELETE ON pipeline_stage_definition
BEGIN
    UPDATE pipeline_stage_run SET stage_definition_id = NULL
    WHERE tenant_id = OLD.tenant_id AND stage_definition_id = OLD.id;
END;

DROP TABLE pipeline_stage_upstream_artifact_v129_backup;
DROP TABLE pipeline_approval_v129_backup;
DROP TABLE pipeline_notification_delivery_v129_backup;
DROP TABLE pipeline_stage_log_chunk_v129_backup;
DROP TABLE pipeline_artifact_index_v129_backup;
DROP TABLE pipeline_stage_run_v129_backup;
DROP TABLE pipeline_run_v129_backup;

INSERT INTO audit_action (code) VALUES ('pipeline.pause');
INSERT INTO audit_action (code) VALUES ('pipeline.resume');
