-- V124: durable approval decisions for paused pipeline stages.

CREATE TABLE pipeline_approval (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    stage_run_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    status VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    requested_at_epoch_millis BIGINT NOT NULL,
    deadline_at_epoch_millis BIGINT NOT NULL,
    approver_ids_json LONGTEXT NOT NULL,
    decided_at_epoch_millis BIGINT NULL,
    decided_by VARCHAR(64) NULL COLLATE utf8mb4_bin,
    comment VARCHAR(512) NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_pipeline_approval_stage UNIQUE (tenant_id, stage_run_id),
    CONSTRAINT fk_pipeline_approval_stage FOREIGN KEY (tenant_id, stage_run_id)
        REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_pipeline_approval_status CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'TIMED_OUT')),
    CONSTRAINT ck_pipeline_approval_decided CHECK (
        status = 'PENDING' OR (decided_at_epoch_millis IS NOT NULL AND decided_by IS NOT NULL)
    )
) ENGINE = InnoDB;

CREATE INDEX idx_pipeline_approval_due ON pipeline_approval (status, deadline_at_epoch_millis);

INSERT INTO audit_action (code) VALUES ('pipeline.approve');
