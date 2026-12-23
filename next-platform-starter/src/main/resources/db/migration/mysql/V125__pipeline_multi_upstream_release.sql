-- V125: immutable upstream artifact links and ordered release batch ids for RELEASE v2.

ALTER TABLE pipeline_stage_run
    ADD COLUMN release_batch_ids_json TEXT NULL;

CREATE TABLE pipeline_stage_upstream_artifact (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    run_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    stage_run_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    upstream_stage_run_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    artifact_index_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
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
) ENGINE = InnoDB;

CREATE INDEX idx_pipeline_upstream_run ON pipeline_stage_upstream_artifact (tenant_id, run_id);
