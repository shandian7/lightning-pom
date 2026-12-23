-- V119: phase-one pipeline definitions, runs, stages, artifact roots and notification deliveries.

CREATE TABLE pipeline_definition (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    name VARCHAR(64) NOT NULL,
    description VARCHAR(512) NOT NULL DEFAULT '',
    enabled INTEGER NOT NULL DEFAULT 1,
    definition_version INTEGER NOT NULL DEFAULT 1,
    next_run_no BIGINT NOT NULL DEFAULT 1,
    created_by VARCHAR(64) NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_by VARCHAR(64) NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    deleted_at_epoch_millis BIGINT,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_pipeline_definition_name UNIQUE (tenant_id, name),
    CONSTRAINT ck_pipeline_definition_version CHECK (definition_version >= 1),
    CONSTRAINT ck_pipeline_definition_next_run CHECK (next_run_no >= 1)
);

CREATE TABLE pipeline_stage_definition (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    definition_id VARCHAR(36) NOT NULL,
    stage_key VARCHAR(64) NOT NULL,
    kind VARCHAR(16) NOT NULL,
    position_index INTEGER NOT NULL,
    config_version INTEGER NOT NULL DEFAULT 1,
    config_json TEXT NOT NULL,
    failure_policy VARCHAR(16) NOT NULL,
    run_if VARCHAR(16) NOT NULL,
    timeout_seconds INTEGER NOT NULL,
    enabled INTEGER NOT NULL DEFAULT 1,
    parallel_group VARCHAR(64),
    created_at_epoch_millis BIGINT NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_pipeline_stage_key UNIQUE (tenant_id, definition_id, stage_key),
    CONSTRAINT uq_pipeline_stage_position UNIQUE (tenant_id, definition_id, position_index),
    CONSTRAINT fk_pipeline_stage_definition FOREIGN KEY (tenant_id, definition_id)
        REFERENCES pipeline_definition (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT ck_pipeline_stage_kind CHECK (kind IN ('BUILD', 'SCRIPT', 'RELEASE', 'NOTIFY', 'APPROVAL')),
    CONSTRAINT ck_pipeline_stage_failure CHECK (failure_policy IN ('STOP', 'CONTINUE')),
    CONSTRAINT ck_pipeline_stage_run_if CHECK (run_if IN ('ON_SUCCESS', 'ON_FAILURE', 'ALWAYS')),
    CONSTRAINT ck_pipeline_stage_timeout CHECK (timeout_seconds > 0)
);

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
    active_slot INTEGER GENERATED ALWAYS AS
        (CASE WHEN status IN ('QUEUED', 'RUNNING', 'PAUSED') THEN 1 ELSE NULL END) VIRTUAL,
    lease_owner_instance_id VARCHAR(64),
    lease_expires_at_epoch_millis BIGINT,
    heartbeat_at_epoch_millis BIGINT,
    fencing_token BIGINT NOT NULL DEFAULT 0,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_pipeline_run_no UNIQUE (tenant_id, definition_id, run_no),
    CONSTRAINT uq_pipeline_run_idempotency UNIQUE (tenant_id, definition_id, idempotency_key),
    CONSTRAINT uq_pipeline_run_active UNIQUE (tenant_id, definition_id, active_slot),
    CONSTRAINT fk_pipeline_run_definition FOREIGN KEY (tenant_id, definition_id)
        REFERENCES pipeline_definition (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT ck_pipeline_run_status CHECK (status IN ('QUEUED', 'RUNNING', 'PAUSED', 'SUCCEEDED', 'FAILED', 'CANCELLED', 'PARTIAL', 'ABNORMAL')),
    CONSTRAINT ck_pipeline_run_trigger CHECK (trigger_source IN ('MANUAL', 'CRON', 'HOOK', 'RERUN')),
    CONSTRAINT ck_pipeline_run_terminal CHECK (status IN ('QUEUED', 'RUNNING', 'PAUSED') OR ended_at_epoch_millis IS NOT NULL),
    CONSTRAINT ck_pipeline_run_lease CHECK (status IN ('QUEUED', 'RUNNING', 'PAUSED') OR lease_expires_at_epoch_millis IS NULL),
    CONSTRAINT ck_pipeline_run_fencing CHECK (fencing_token >= 0)
);

CREATE INDEX idx_pipeline_run_history ON pipeline_run (tenant_id, definition_id, run_no DESC);
CREATE INDEX idx_pipeline_run_lease ON pipeline_run (status, lease_expires_at_epoch_millis);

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
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_pipeline_stage_attempt UNIQUE (tenant_id, run_id, stage_key, attempt, target_key),
    CONSTRAINT fk_pipeline_stage_run FOREIGN KEY (tenant_id, run_id)
        REFERENCES pipeline_run (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_pipeline_stage_run_definition FOREIGN KEY (tenant_id, stage_definition_id)
        REFERENCES pipeline_stage_definition (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT ck_pipeline_stage_status CHECK (status IN ('QUEUED', 'RUNNING', 'WAITING_APPROVAL', 'SUCCEEDED', 'FAILED', 'SKIPPED', 'CANCELLED', 'PARTIAL', 'ABNORMAL')),
    CONSTRAINT ck_pipeline_stage_target CHECK (target_kind IN ('AGENT', 'RUNNER', 'CHANNEL')),
    CONSTRAINT ck_pipeline_stage_attempt CHECK (attempt >= 1),
    CONSTRAINT ck_pipeline_stage_cancel CHECK (cancel_ack_result IN ('PENDING', 'EXITED', 'ALREADY_EXITED', 'NOT_FOUND', 'UNREACHABLE', 'TIMEOUT')),
    CONSTRAINT ck_pipeline_stage_terminal CHECK (status IN ('QUEUED', 'RUNNING', 'WAITING_APPROVAL') OR ended_at_epoch_millis IS NOT NULL)
);

CREATE INDEX idx_pipeline_stage_run_order ON pipeline_stage_run (tenant_id, run_id, id);
CREATE INDEX idx_pipeline_stage_timeout ON pipeline_stage_run (status, timeout_deadline_at_epoch_millis);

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
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_pipeline_artifact_root UNIQUE (tenant_id, stage_run_id, artifact_root),
    CONSTRAINT fk_pipeline_artifact_run FOREIGN KEY (tenant_id, run_id)
        REFERENCES pipeline_run (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_pipeline_artifact_stage FOREIGN KEY (tenant_id, stage_run_id)
        REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_pipeline_artifact_counts CHECK (file_count >= 0 AND total_bytes >= 0)
);

CREATE INDEX idx_pipeline_artifact_run ON pipeline_artifact_index (tenant_id, run_id);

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
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_pipeline_notification_stage UNIQUE (tenant_id, stage_run_id),
    CONSTRAINT fk_pipeline_notification_stage FOREIGN KEY (tenant_id, stage_run_id)
        REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_pipeline_notification_status CHECK (status IN ('PENDING', 'SENT', 'DEAD', 'CANCELLED')),
    CONSTRAINT ck_pipeline_notification_attempts CHECK (attempts >= 0)
);

CREATE INDEX idx_pipeline_notification_due ON pipeline_notification_delivery (status, next_attempt_at_epoch_millis);

INSERT INTO audit_action (code) VALUES ('pipeline.create');
INSERT INTO audit_action (code) VALUES ('pipeline.update');
INSERT INTO audit_action (code) VALUES ('pipeline.delete');
INSERT INTO audit_action (code) VALUES ('pipeline.copy');
INSERT INTO audit_action (code) VALUES ('pipeline.run');
INSERT INTO audit_action (code) VALUES ('pipeline.cancel');
INSERT INTO audit_action (code) VALUES ('pipeline.rerun');
INSERT INTO audit_action (code) VALUES ('pipeline.agent.unreported');
