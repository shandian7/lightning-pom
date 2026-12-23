-- V124: durable approval decisions for paused pipeline stages.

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
    CONSTRAINT ck_pipeline_approval_status CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'TIMED_OUT')),
    CONSTRAINT ck_pipeline_approval_decided CHECK (
        status = 'PENDING' OR (decided_at_epoch_millis IS NOT NULL AND decided_by IS NOT NULL)
    )
);

CREATE INDEX idx_pipeline_approval_due ON pipeline_approval (status, deadline_at_epoch_millis);

INSERT INTO audit_action (code) VALUES ('pipeline.approve');
