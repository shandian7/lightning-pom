-- V142: cross-tenant sub-pipeline lineage, ASYNC delivery and immutable artifact references.

CREATE TABLE pipeline_cross_tenant_run_link (
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    parent_tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    parent_run_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    parent_stage_run_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    parent_definition_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    child_tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    child_run_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    child_definition_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    grant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    instance_key VARCHAR(128) NOT NULL COLLATE utf8mb4_bin,
    call_depth INTEGER NOT NULL,
    mode VARCHAR(8) NOT NULL COLLATE utf8mb4_bin,
    state VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    attempts INTEGER NOT NULL DEFAULT 0,
    next_attempt_at_epoch_millis BIGINT NOT NULL,
    claim_token VARCHAR(64) NULL COLLATE utf8mb4_bin,
    claim_expires_at_epoch_millis BIGINT NULL,
    last_error VARCHAR(1024) NULL COLLATE utf8mb4_bin,
    applied_at_epoch_millis BIGINT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uq_pipeline_cross_tenant_parent UNIQUE
        (parent_tenant_id, parent_run_id, parent_stage_run_id),
    CONSTRAINT uq_pipeline_cross_tenant_child UNIQUE (child_tenant_id, child_run_id),
    CONSTRAINT ck_pipeline_cross_tenant_mode CHECK (mode IN ('SYNC','ASYNC')),
    CONSTRAINT ck_pipeline_cross_tenant_state CHECK (state IN ('PENDING','CLAIMED','APPLIED','FAILED')),
    CONSTRAINT ck_pipeline_cross_tenant_depth CHECK (call_depth BETWEEN 0 AND 8),
    CONSTRAINT ck_pipeline_cross_tenant_attempts CHECK (attempts >= 0),
    CONSTRAINT fk_pipeline_cross_tenant_parent_run FOREIGN KEY (parent_tenant_id, parent_run_id)
        REFERENCES pipeline_run (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_pipeline_cross_tenant_parent_stage FOREIGN KEY (parent_tenant_id, parent_stage_run_id)
        REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_pipeline_cross_tenant_child_run FOREIGN KEY (child_tenant_id, child_run_id)
        REFERENCES pipeline_run (tenant_id, id) ON DELETE CASCADE
) ENGINE = InnoDB;

CREATE INDEX idx_pipeline_cross_tenant_due
    ON pipeline_cross_tenant_run_link (mode, state, next_attempt_at_epoch_millis, created_at_epoch_millis);
CREATE INDEX idx_pipeline_cross_tenant_claim
    ON pipeline_cross_tenant_run_link (mode, state, claim_expires_at_epoch_millis);
CREATE INDEX idx_pipeline_cross_tenant_parent_run
    ON pipeline_cross_tenant_run_link (parent_tenant_id, parent_run_id);

CREATE TABLE pipeline_cross_tenant_artifact_link (
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    run_link_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    parent_tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    parent_run_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    parent_stage_run_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    child_tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    child_run_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    child_stage_run_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    artifact_index_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    created_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uq_pipeline_cross_tenant_artifact UNIQUE
        (parent_tenant_id, parent_run_id, parent_stage_run_id, child_tenant_id, child_run_id,
         child_stage_run_id, artifact_index_id),
    CONSTRAINT fk_pipeline_cross_tenant_artifact_run_link FOREIGN KEY (run_link_id)
        REFERENCES pipeline_cross_tenant_run_link (id) ON DELETE CASCADE,
    CONSTRAINT fk_pipeline_cross_tenant_artifact_parent_run FOREIGN KEY (parent_tenant_id, parent_run_id)
        REFERENCES pipeline_run (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_pipeline_cross_tenant_artifact_parent_stage FOREIGN KEY (parent_tenant_id, parent_stage_run_id)
        REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_pipeline_cross_tenant_artifact_child_run FOREIGN KEY (child_tenant_id, child_run_id)
        REFERENCES pipeline_run (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_pipeline_cross_tenant_artifact_child_stage FOREIGN KEY (child_tenant_id, child_stage_run_id)
        REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_pipeline_cross_tenant_artifact_index FOREIGN KEY (child_tenant_id, artifact_index_id)
        REFERENCES pipeline_artifact_index (tenant_id, id) ON DELETE CASCADE
) ENGINE = InnoDB;

CREATE INDEX idx_pipeline_cross_tenant_artifact_parent
    ON pipeline_cross_tenant_artifact_link (parent_tenant_id, parent_run_id, parent_stage_run_id);
CREATE INDEX idx_pipeline_cross_tenant_artifact_child
    ON pipeline_cross_tenant_artifact_link (child_tenant_id, child_run_id, artifact_index_id);
