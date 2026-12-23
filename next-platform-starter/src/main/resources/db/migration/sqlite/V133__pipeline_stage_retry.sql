-- V133: idempotent manual stage retry requests preserve the original attempt history.

CREATE TABLE pipeline_stage_retry_request (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    run_id VARCHAR(36) NOT NULL,
    stage_run_id VARCHAR(36) NOT NULL,
    instance_key VARCHAR(128) NOT NULL,
    target_key VARCHAR(128) NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    request_sha256 VARCHAR(64) NOT NULL,
    result_attempt INTEGER NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    UNIQUE (tenant_id, run_id, idempotency_key),
    FOREIGN KEY (tenant_id, run_id) REFERENCES pipeline_run (tenant_id, id) ON DELETE CASCADE,
    FOREIGN KEY (tenant_id, stage_run_id) REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE CASCADE,
    CHECK (result_attempt IS NULL OR result_attempt >= 1)
);

INSERT INTO audit_action (code) VALUES ('pipeline.run.retry.stage');
