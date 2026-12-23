-- V130: composition events and the durable orchestration tables shared by later phase-three slices.

ALTER TABLE pipeline_stage_definition DROP CHECK ck_pipeline_stage_kind;
ALTER TABLE pipeline_stage_definition
    ADD CONSTRAINT ck_pipeline_stage_kind CHECK (kind IN ('BUILD','SCRIPT','RELEASE','NOTIFY','APPROVAL','PIPELINE'));

CREATE TABLE pipeline_chain_trigger (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    upstream_definition_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    downstream_definition_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    downstream_definition_version INTEGER NULL,
    parameter_mapping_json LONGTEXT NOT NULL,
    on_status VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    when_expression LONGTEXT NULL,
    on_busy VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    queue_ttl_seconds INTEGER NOT NULL DEFAULT 3600,
    grant_id VARCHAR(36) NULL COLLATE utf8mb4_bin,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    created_by VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_by VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_pipeline_chain_edge UNIQUE
        (tenant_id, upstream_definition_id, downstream_definition_id, on_status),
    CONSTRAINT ck_pipeline_chain_self CHECK (upstream_definition_id <> downstream_definition_id),
    CONSTRAINT ck_pipeline_chain_status CHECK (on_status IN ('SUCCEEDED','FAILED','PARTIAL','ABNORMAL','CANCELLED','ANY')),
    CONSTRAINT ck_pipeline_chain_busy CHECK (on_busy IN ('SKIP','QUEUE'))
) ENGINE = InnoDB;

CREATE TABLE pipeline_chain_event (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    chain_trigger_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    upstream_definition_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    downstream_definition_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    upstream_run_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    upstream_status VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    on_status VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    state VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    reason VARCHAR(64) NULL COLLATE utf8mb4_bin,
    downstream_run_id VARCHAR(36) NULL COLLATE utf8mb4_bin,
    attempts INTEGER NOT NULL DEFAULT 0,
    next_attempt_at_epoch_millis BIGINT NULL,
    claim_token VARCHAR(64) NULL COLLATE utf8mb4_bin,
    claim_expires_at_epoch_millis BIGINT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_pipeline_chain_event UNIQUE (tenant_id, chain_trigger_id, upstream_run_id),
    CONSTRAINT ck_pipeline_chain_event_state CHECK (state IN ('PENDING','CLAIMED','STARTED','SKIPPED','FAILED','EXPIRED')),
    CONSTRAINT ck_pipeline_chain_event_status CHECK (on_status IN ('SUCCEEDED','FAILED','PARTIAL','ABNORMAL','CANCELLED','ANY')),
    CONSTRAINT ck_pipeline_chain_event_upstream_status CHECK (upstream_status IN ('SUCCEEDED','FAILED','PARTIAL','ABNORMAL','CANCELLED')),
    CONSTRAINT ck_pipeline_chain_event_attempts CHECK (attempts >= 0),
    CONSTRAINT fk_pipeline_chain_event_trigger FOREIGN KEY (tenant_id, chain_trigger_id)
        REFERENCES pipeline_chain_trigger (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_pipeline_chain_event_upstream FOREIGN KEY (tenant_id, upstream_run_id)
        REFERENCES pipeline_run (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_pipeline_chain_event_downstream FOREIGN KEY (tenant_id, downstream_run_id)
        REFERENCES pipeline_run (tenant_id, id) ON DELETE RESTRICT
) ENGINE = InnoDB;

CREATE INDEX idx_pipeline_chain_event_due ON pipeline_chain_event (state, next_attempt_at_epoch_millis);
CREATE INDEX idx_pipeline_chain_event_claim ON pipeline_chain_event (state, claim_expires_at_epoch_millis);
CREATE INDEX idx_pipeline_chain_event_upstream ON pipeline_chain_event (tenant_id, upstream_run_id);

CREATE TABLE pipeline_grant (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    direction VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    counterparty_tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    upstream_definition_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    downstream_definition_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    scopes_json LONGTEXT NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    expires_at_epoch_millis BIGINT NULL,
    created_by VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    approved_by VARCHAR(64) NULL COLLATE utf8mb4_bin,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_pipeline_grant_scope UNIQUE
        (tenant_id, direction, counterparty_tenant_id, upstream_definition_id, downstream_definition_id),
    CONSTRAINT ck_pipeline_grant_direction CHECK (direction IN ('INBOUND','OUTBOUND')),
    CONSTRAINT ck_pipeline_grant_scopes CHECK (length(scopes_json) <= 2048)
) ENGINE = InnoDB;

CREATE INDEX idx_pipeline_grant_pair ON pipeline_grant (tenant_id, upstream_definition_id, downstream_definition_id);
CREATE INDEX idx_pipeline_grant_counterparty ON pipeline_grant (tenant_id, counterparty_tenant_id, enabled);

CREATE TABLE pipeline_template_share (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    template_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    grantee_tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    scopes_json LONGTEXT NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    expires_at_epoch_millis BIGINT NULL,
    created_by VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    approved_by VARCHAR(64) NULL COLLATE utf8mb4_bin,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_pipeline_template_share UNIQUE (tenant_id, template_id, grantee_tenant_id),
    CONSTRAINT ck_pipeline_template_share_scopes CHECK (length(scopes_json) <= 2048),
    CONSTRAINT fk_pipeline_template_share_template FOREIGN KEY (tenant_id, template_id)
        REFERENCES pipeline_template (tenant_id, id) ON DELETE CASCADE
) ENGINE = InnoDB;

CREATE INDEX idx_pipeline_template_share_grantee
    ON pipeline_template_share (grantee_tenant_id, enabled, expires_at_epoch_millis);

CREATE TABLE pipeline_queue_item (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    subject_type VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    subject_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    run_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    stage_run_id VARCHAR(36) NULL COLLATE utf8mb4_bin,
    concurrency_key VARCHAR(128) NOT NULL COLLATE utf8mb4_bin,
    priority INTEGER NOT NULL DEFAULT 5,
    state VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    queued_at_epoch_millis BIGINT NOT NULL,
    expires_at_epoch_millis BIGINT NOT NULL,
    claim_token VARCHAR(64) NULL COLLATE utf8mb4_bin,
    claim_expires_at_epoch_millis BIGINT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_pipeline_queue_subject UNIQUE (tenant_id, subject_type, subject_id),
    CONSTRAINT ck_pipeline_queue_subject CHECK (subject_type IN ('RUN','STAGE')),
    CONSTRAINT ck_pipeline_queue_state CHECK (state IN ('WAITING','CLAIMED','ADMITTED','EXPIRED','CANCELLED'))
) ENGINE = InnoDB;

CREATE INDEX idx_pipeline_queue_due ON pipeline_queue_item (tenant_id, state, priority, queued_at_epoch_millis);
CREATE INDEX idx_pipeline_queue_claim ON pipeline_queue_item (tenant_id, state, claim_expires_at_epoch_millis);

CREATE TABLE pipeline_resource_lock (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    lock_key VARCHAR(128) NOT NULL COLLATE utf8mb4_bin,
    holder_type VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    holder_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    acquired_at_epoch_millis BIGINT NOT NULL,
    released_at_epoch_millis BIGINT NULL,
    PRIMARY KEY (tenant_id, lock_key, holder_type, holder_id),
    CONSTRAINT ck_pipeline_lock_holder CHECK (holder_type IN ('RUN','STAGE'))
) ENGINE = InnoDB;

CREATE INDEX idx_pipeline_lock_active ON pipeline_resource_lock (tenant_id, lock_key, released_at_epoch_millis);

CREATE TABLE pipeline_concurrency_policy (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    scope VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    scope_key VARCHAR(128) NOT NULL COLLATE utf8mb4_bin,
    max_active_runs INTEGER NOT NULL DEFAULT 50,
    max_active_stages INTEGER NOT NULL DEFAULT 200,
    weight INTEGER NOT NULL DEFAULT 1,
    version INTEGER NOT NULL DEFAULT 1,
    updated_by VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, scope, scope_key),
    CONSTRAINT ck_pipeline_policy_scope CHECK (scope IN ('TENANT','DEFINITION','GLOBAL')),
    CONSTRAINT ck_pipeline_policy_runs CHECK (max_active_runs > 0),
    CONSTRAINT ck_pipeline_policy_stages CHECK (max_active_stages > 0)
) ENGINE = InnoDB;

CREATE TABLE pipeline_subrun_event (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    parent_run_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    parent_stage_run_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    sub_run_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    state VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    payload_json LONGTEXT NOT NULL,
    claim_token VARCHAR(64) NULL COLLATE utf8mb4_bin,
    claim_expires_at_epoch_millis BIGINT NULL,
    applied_at_epoch_millis BIGINT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_pipeline_subrun_event UNIQUE
        (tenant_id, parent_run_id, parent_stage_run_id, sub_run_id),
    CONSTRAINT ck_pipeline_subrun_event_state CHECK (state IN ('PENDING','CLAIMED','APPLIED','FAILED')),
    CONSTRAINT fk_pipeline_subrun_event_parent FOREIGN KEY (tenant_id, parent_run_id)
        REFERENCES pipeline_run (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_pipeline_subrun_event_stage FOREIGN KEY (tenant_id, parent_stage_run_id)
        REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_pipeline_subrun_event_child FOREIGN KEY (tenant_id, sub_run_id)
        REFERENCES pipeline_run (tenant_id, id) ON DELETE CASCADE
) ENGINE = InnoDB;

CREATE INDEX idx_pipeline_subrun_event_due ON pipeline_subrun_event (tenant_id, state, created_at_epoch_millis);

ALTER TABLE pipeline_stage_upstream_artifact
    DROP INDEX uq_pipeline_upstream_stage,
    ADD CONSTRAINT uq_pipeline_upstream_artifact UNIQUE
        (tenant_id, stage_run_id, upstream_stage_run_id, artifact_index_id);

CREATE TABLE pipeline_approval_vote (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    approval_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    approver_id VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    decision VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    comment VARCHAR(512) NULL,
    decided_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, approval_id, approver_id),
    CONSTRAINT fk_pipeline_approval_vote FOREIGN KEY (tenant_id, approval_id)
        REFERENCES pipeline_approval (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_pipeline_approval_vote CHECK (decision IN ('APPROVE','REJECT'))
) ENGINE = InnoDB;
