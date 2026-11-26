-- V119: phase-one pipeline definitions, runs, stages, artifact roots and notification deliveries.

CREATE TABLE pipeline_definition (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    name VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    description VARCHAR(512) NOT NULL DEFAULT '',
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    definition_version INTEGER NOT NULL DEFAULT 1,
    next_run_no BIGINT NOT NULL DEFAULT 1,
    created_by VARCHAR(64) NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_by VARCHAR(64) NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    deleted_at_epoch_millis BIGINT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_pipeline_definition_name UNIQUE (tenant_id, name),
    CONSTRAINT ck_pipeline_definition_version CHECK (definition_version >= 1),
    CONSTRAINT ck_pipeline_definition_next_run CHECK (next_run_no >= 1)
) ENGINE = InnoDB;

CREATE TABLE pipeline_stage_definition (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    definition_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    stage_key VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    kind VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    position_index INTEGER NOT NULL,
    config_version INTEGER NOT NULL DEFAULT 1,
    config_json LONGTEXT NOT NULL,
    failure_policy VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    run_if VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    timeout_seconds INTEGER NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    parallel_group VARCHAR(64) NULL COLLATE utf8mb4_bin,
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
) ENGINE = InnoDB;

CREATE TABLE pipeline_run (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    definition_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    definition_version INTEGER NOT NULL,
    definition_snapshot_json LONGTEXT NOT NULL,
    run_no BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    trigger_source VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    triggered_by VARCHAR(64) NOT NULL,
    idempotency_key VARCHAR(128) NULL COLLATE utf8mb4_bin,
    rerun_of VARCHAR(36) NULL COLLATE utf8mb4_bin,
    cancel_requested_at_epoch_millis BIGINT NULL,
    cancel_deadline_at_epoch_millis BIGINT NULL,
    started_at_epoch_millis BIGINT NULL,
    ended_at_epoch_millis BIGINT NULL,
    error_code VARCHAR(64) NULL COLLATE utf8mb4_bin,
    error_message VARCHAR(512) NULL,
    active_slot TINYINT GENERATED ALWAYS AS
        (CASE WHEN status IN ('QUEUED', 'RUNNING', 'PAUSED') THEN 1 ELSE NULL END) VIRTUAL,
    lease_owner_instance_id VARCHAR(64) NULL COLLATE utf8mb4_bin,
    lease_expires_at_epoch_millis BIGINT NULL,
    heartbeat_at_epoch_millis BIGINT NULL,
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
) ENGINE = InnoDB;

CREATE INDEX idx_pipeline_run_history ON pipeline_run (tenant_id, definition_id, run_no DESC);
CREATE INDEX idx_pipeline_run_lease ON pipeline_run (status, lease_expires_at_epoch_millis);

CREATE TABLE pipeline_stage_run (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    run_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    stage_definition_id VARCHAR(36) NULL COLLATE utf8mb4_bin,
    stage_key VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    attempt INTEGER NOT NULL DEFAULT 1,
    target_key VARCHAR(128) NOT NULL DEFAULT '',
    target_kind VARCHAR(16) NULL COLLATE utf8mb4_bin,
    target_id VARCHAR(36) NULL COLLATE utf8mb4_bin,
    status VARCHAR(24) NOT NULL COLLATE utf8mb4_bin,
    config_version INTEGER NOT NULL DEFAULT 1,
    config_json LONGTEXT NOT NULL,
    resolved_config_json LONGTEXT NOT NULL,
    upstream_stage_run_id VARCHAR(36) NULL COLLATE utf8mb4_bin,
    build_run_id VARCHAR(36) NULL COLLATE utf8mb4_bin,
    release_batch_id VARCHAR(36) NULL COLLATE utf8mb4_bin,
    script_run_id VARCHAR(36) NULL COLLATE utf8mb4_bin,
    command_run_id VARCHAR(36) NULL COLLATE utf8mb4_bin,
    notification_delivery_id VARCHAR(36) NULL COLLATE utf8mb4_bin,
    runner_id VARCHAR(36) NULL COLLATE utf8mb4_bin,
    log_cursor BIGINT NOT NULL DEFAULT 1,
    log_bytes BIGINT NOT NULL DEFAULT 0,
    build_log_cursor BIGINT NOT NULL DEFAULT 0,
    log_truncated BOOLEAN NOT NULL DEFAULT FALSE,
    artifact_count INTEGER NOT NULL DEFAULT 0,
    error_code VARCHAR(64) NULL COLLATE utf8mb4_bin,
    error_message VARCHAR(512) NULL,
    reason VARCHAR(64) NULL COLLATE utf8mb4_bin,
    timeout_deadline_at_epoch_millis BIGINT NULL,
    cancel_requested_at_epoch_millis BIGINT NULL,
    cancel_ack_token VARCHAR(64) NULL COLLATE utf8mb4_bin,
    cancel_ack_at_epoch_millis BIGINT NULL,
    cancel_ack_result VARCHAR(24) NULL COLLATE utf8mb4_bin,
    started_at_epoch_millis BIGINT NULL,
    ended_at_epoch_millis BIGINT NULL,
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
) ENGINE = InnoDB;

CREATE INDEX idx_pipeline_stage_run_order ON pipeline_stage_run (tenant_id, run_id, id);
CREATE INDEX idx_pipeline_stage_timeout ON pipeline_stage_run (status, timeout_deadline_at_epoch_millis);

CREATE TABLE pipeline_artifact_index (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    run_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    stage_run_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    build_run_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    config_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    build_no BIGINT NOT NULL,
    runner_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    artifact_root VARCHAR(512) NOT NULL,
    manifest_path VARCHAR(512) NOT NULL,
    manifest_sha256 VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    file_count INTEGER NOT NULL,
    total_bytes BIGINT NOT NULL,
    expires_at_epoch_millis BIGINT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_pipeline_artifact_root UNIQUE (tenant_id, stage_run_id, artifact_root),
    CONSTRAINT fk_pipeline_artifact_run FOREIGN KEY (tenant_id, run_id)
        REFERENCES pipeline_run (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_pipeline_artifact_stage FOREIGN KEY (tenant_id, stage_run_id)
        REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_pipeline_artifact_counts CHECK (file_count >= 0 AND total_bytes >= 0)
) ENGINE = InnoDB;

CREATE INDEX idx_pipeline_artifact_run ON pipeline_artifact_index (tenant_id, run_id);

CREATE TABLE pipeline_notification_delivery (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    stage_run_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    channel_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    status VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    attempts INTEGER NOT NULL DEFAULT 0,
    next_attempt_at_epoch_millis BIGINT NULL,
    last_attempt_at_epoch_millis BIGINT NULL,
    last_error VARCHAR(400) NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_pipeline_notification_stage UNIQUE (tenant_id, stage_run_id),
    CONSTRAINT fk_pipeline_notification_stage FOREIGN KEY (tenant_id, stage_run_id)
        REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_pipeline_notification_status CHECK (status IN ('PENDING', 'SENT', 'DEAD', 'CANCELLED')),
    CONSTRAINT ck_pipeline_notification_attempts CHECK (attempts >= 0)
) ENGINE = InnoDB;

CREATE INDEX idx_pipeline_notification_due ON pipeline_notification_delivery (status, next_attempt_at_epoch_millis);

INSERT INTO audit_action (code) VALUES ('pipeline.create');
INSERT INTO audit_action (code) VALUES ('pipeline.update');
INSERT INTO audit_action (code) VALUES ('pipeline.delete');
INSERT INTO audit_action (code) VALUES ('pipeline.copy');
INSERT INTO audit_action (code) VALUES ('pipeline.run');
INSERT INTO audit_action (code) VALUES ('pipeline.cancel');
INSERT INTO audit_action (code) VALUES ('pipeline.rerun');
INSERT INTO audit_action (code) VALUES ('pipeline.agent.unreported');
