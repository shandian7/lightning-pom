-- V133: idempotent manual stage retry requests preserve the original attempt history.

CREATE TABLE pipeline_stage_retry_request (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    run_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    stage_run_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    instance_key VARCHAR(128) NOT NULL COLLATE utf8mb4_bin,
    target_key VARCHAR(128) NOT NULL COLLATE utf8mb4_bin,
    idempotency_key VARCHAR(128) NOT NULL COLLATE utf8mb4_bin,
    request_sha256 VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    result_attempt INTEGER NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_pipeline_stage_retry_idempotency UNIQUE (tenant_id, run_id, idempotency_key),
    CONSTRAINT fk_pipeline_stage_retry_run FOREIGN KEY (tenant_id, run_id)
        REFERENCES pipeline_run (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_pipeline_stage_retry_stage FOREIGN KEY (tenant_id, stage_run_id)
        REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_pipeline_stage_retry_attempt CHECK (result_attempt IS NULL OR result_attempt >= 1)
) ENGINE = InnoDB;

INSERT INTO audit_action (code) VALUES ('pipeline.run.retry.stage');
