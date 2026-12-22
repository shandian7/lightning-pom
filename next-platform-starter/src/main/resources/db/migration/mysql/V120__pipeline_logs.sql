-- V120: immutable, cursor-addressed stage log chunks and their retention index.

CREATE TABLE pipeline_stage_log_chunk (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    run_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    stage_run_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    seq_start BIGINT NOT NULL,
    seq_end BIGINT NOT NULL,
    encoding VARCHAR(16) NOT NULL DEFAULT 'IDENTITY' COLLATE utf8mb4_bin,
    content LONGTEXT NOT NULL,
    bytes BIGINT NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_pipeline_log_seq UNIQUE (tenant_id, stage_run_id, seq_start),
    CONSTRAINT fk_pipeline_log_run FOREIGN KEY (tenant_id, run_id)
        REFERENCES pipeline_run (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_pipeline_log_stage FOREIGN KEY (tenant_id, stage_run_id)
        REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_pipeline_log_sequence CHECK (seq_start >= 1 AND seq_end >= seq_start),
    CONSTRAINT ck_pipeline_log_encoding CHECK (encoding IN ('IDENTITY', 'GZIP')),
    CONSTRAINT ck_pipeline_log_bytes CHECK (bytes >= 0)
) ENGINE = InnoDB;

CREATE INDEX idx_pipeline_log_cursor ON pipeline_stage_log_chunk (tenant_id, stage_run_id, seq_start);
CREATE INDEX idx_pipeline_log_retention ON pipeline_stage_log_chunk (created_at_epoch_millis);
