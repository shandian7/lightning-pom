-- V130: composition events and the durable orchestration tables shared by later phase-three slices.
-- SQLite rebuilds pipeline_stage_definition to extend the kind CHECK while historical stage runs keep their FK.
-- Deferring checks lets the old table disappear inside Flyway's transaction; the restored ids satisfy them at commit.
PRAGMA defer_foreign_keys = ON;

DROP TRIGGER IF EXISTS trg_pipeline_stage_definition_history_detach;
CREATE TABLE pipeline_stage_definition_v130_backup AS SELECT * FROM pipeline_stage_definition;
DROP TABLE pipeline_stage_definition;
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
    depends_on_json TEXT NOT NULL DEFAULT '[]',
    orchestration_json TEXT NOT NULL DEFAULT '{}',
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_pipeline_stage_key UNIQUE (tenant_id, definition_id, stage_key),
    CONSTRAINT uq_pipeline_stage_position UNIQUE (tenant_id, definition_id, position_index),
    CONSTRAINT fk_pipeline_stage_definition FOREIGN KEY (tenant_id, definition_id)
        REFERENCES pipeline_definition (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT ck_pipeline_stage_kind CHECK (kind IN ('BUILD','SCRIPT','RELEASE','NOTIFY','APPROVAL','PIPELINE')),
    CONSTRAINT ck_pipeline_stage_failure CHECK (failure_policy IN ('STOP','CONTINUE')),
    CONSTRAINT ck_pipeline_stage_run_if CHECK (run_if IN ('ON_SUCCESS','ON_FAILURE','ALWAYS')),
    CONSTRAINT ck_pipeline_stage_timeout CHECK (timeout_seconds > 0)
);
INSERT INTO pipeline_stage_definition (
    tenant_id, id, definition_id, stage_key, kind, position_index, config_version, config_json,
    failure_policy, run_if, timeout_seconds, enabled, parallel_group, created_at_epoch_millis,
    updated_at_epoch_millis, depends_on_json, orchestration_json)
SELECT tenant_id, id, definition_id, stage_key, kind, position_index, config_version, config_json,
    failure_policy, run_if, timeout_seconds, enabled, parallel_group, created_at_epoch_millis,
    updated_at_epoch_millis, depends_on_json, orchestration_json
FROM pipeline_stage_definition_v130_backup;
DROP TABLE pipeline_stage_definition_v130_backup;
CREATE TRIGGER trg_pipeline_stage_definition_history_detach
BEFORE DELETE ON pipeline_stage_definition
BEGIN
    UPDATE pipeline_stage_run SET stage_definition_id = NULL
    WHERE tenant_id = OLD.tenant_id AND stage_definition_id = OLD.id;
END;

CREATE TABLE pipeline_chain_trigger (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    upstream_definition_id VARCHAR(36) NOT NULL,
    downstream_definition_id VARCHAR(36) NOT NULL,
    downstream_definition_version INTEGER,
    parameter_mapping_json TEXT NOT NULL,
    on_status VARCHAR(16) NOT NULL,
    when_expression TEXT,
    on_busy VARCHAR(16) NOT NULL,
    queue_ttl_seconds INTEGER NOT NULL DEFAULT 3600,
    grant_id VARCHAR(36),
    enabled INTEGER NOT NULL DEFAULT 1,
    created_by VARCHAR(64) NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_by VARCHAR(64) NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_pipeline_chain_edge UNIQUE
        (tenant_id, upstream_definition_id, downstream_definition_id, on_status),
    CONSTRAINT ck_pipeline_chain_self CHECK (upstream_definition_id <> downstream_definition_id),
    CONSTRAINT ck_pipeline_chain_status CHECK (on_status IN ('SUCCEEDED','FAILED','PARTIAL','ABNORMAL','CANCELLED','ANY')),
    CONSTRAINT ck_pipeline_chain_busy CHECK (on_busy IN ('SKIP','QUEUE'))
);

CREATE TABLE pipeline_chain_event (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    chain_trigger_id VARCHAR(36) NOT NULL,
    upstream_definition_id VARCHAR(36) NOT NULL,
    downstream_definition_id VARCHAR(36) NOT NULL,
    upstream_run_id VARCHAR(36) NOT NULL,
    upstream_status VARCHAR(16) NOT NULL,
    on_status VARCHAR(16) NOT NULL,
    state VARCHAR(16) NOT NULL,
    reason VARCHAR(64),
    downstream_run_id VARCHAR(36),
    attempts INTEGER NOT NULL DEFAULT 0,
    next_attempt_at_epoch_millis BIGINT,
    claim_token VARCHAR(64),
    claim_expires_at_epoch_millis BIGINT,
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
);

CREATE INDEX idx_pipeline_chain_event_due ON pipeline_chain_event (state, next_attempt_at_epoch_millis);
CREATE INDEX idx_pipeline_chain_event_claim ON pipeline_chain_event (state, claim_expires_at_epoch_millis);
CREATE INDEX idx_pipeline_chain_event_upstream ON pipeline_chain_event (tenant_id, upstream_run_id);

CREATE TABLE pipeline_grant (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    direction VARCHAR(16) NOT NULL,
    counterparty_tenant_id VARCHAR(36) NOT NULL,
    upstream_definition_id VARCHAR(36) NOT NULL,
    downstream_definition_id VARCHAR(36) NOT NULL,
    scopes_json TEXT NOT NULL,
    enabled INTEGER NOT NULL DEFAULT 1,
    expires_at_epoch_millis BIGINT,
    created_by VARCHAR(64) NOT NULL,
    approved_by VARCHAR(64),
    created_at_epoch_millis BIGINT NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_pipeline_grant_scope UNIQUE
        (tenant_id, direction, counterparty_tenant_id, upstream_definition_id, downstream_definition_id),
    CONSTRAINT ck_pipeline_grant_direction CHECK (direction IN ('INBOUND','OUTBOUND')),
    CONSTRAINT ck_pipeline_grant_scopes CHECK (length(scopes_json) <= 2048)
);

CREATE INDEX idx_pipeline_grant_pair ON pipeline_grant (tenant_id, upstream_definition_id, downstream_definition_id);
CREATE INDEX idx_pipeline_grant_counterparty ON pipeline_grant (tenant_id, counterparty_tenant_id, enabled);

CREATE TABLE pipeline_template_share (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    template_id VARCHAR(36) NOT NULL,
    grantee_tenant_id VARCHAR(36) NOT NULL,
    scopes_json TEXT NOT NULL,
    enabled INTEGER NOT NULL DEFAULT 1,
    expires_at_epoch_millis BIGINT,
    created_by VARCHAR(64) NOT NULL,
    approved_by VARCHAR(64),
    created_at_epoch_millis BIGINT NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_pipeline_template_share UNIQUE (tenant_id, template_id, grantee_tenant_id),
    CONSTRAINT ck_pipeline_template_share_scopes CHECK (length(scopes_json) <= 2048),
    CONSTRAINT fk_pipeline_template_share_template FOREIGN KEY (tenant_id, template_id)
        REFERENCES pipeline_template (tenant_id, id) ON DELETE CASCADE
);

CREATE INDEX idx_pipeline_template_share_grantee
    ON pipeline_template_share (grantee_tenant_id, enabled, expires_at_epoch_millis);

CREATE TABLE pipeline_queue_item (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    subject_type VARCHAR(16) NOT NULL,
    subject_id VARCHAR(36) NOT NULL,
    run_id VARCHAR(36) NOT NULL,
    stage_run_id VARCHAR(36),
    concurrency_key VARCHAR(128) NOT NULL,
    priority INTEGER NOT NULL DEFAULT 5,
    state VARCHAR(16) NOT NULL,
    queued_at_epoch_millis BIGINT NOT NULL,
    expires_at_epoch_millis BIGINT NOT NULL,
    claim_token VARCHAR(64),
    claim_expires_at_epoch_millis BIGINT,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_pipeline_queue_subject UNIQUE (tenant_id, subject_type, subject_id),
    CONSTRAINT ck_pipeline_queue_subject CHECK (subject_type IN ('RUN','STAGE')),
    CONSTRAINT ck_pipeline_queue_state CHECK (state IN ('WAITING','CLAIMED','ADMITTED','EXPIRED','CANCELLED'))
);

CREATE INDEX idx_pipeline_queue_due ON pipeline_queue_item (tenant_id, state, priority, queued_at_epoch_millis);
CREATE INDEX idx_pipeline_queue_claim ON pipeline_queue_item (tenant_id, state, claim_expires_at_epoch_millis);

CREATE TABLE pipeline_resource_lock (
    tenant_id VARCHAR(36) NOT NULL,
    lock_key VARCHAR(128) NOT NULL,
    holder_type VARCHAR(16) NOT NULL,
    holder_id VARCHAR(36) NOT NULL,
    acquired_at_epoch_millis BIGINT NOT NULL,
    released_at_epoch_millis BIGINT,
    PRIMARY KEY (tenant_id, lock_key, holder_type, holder_id),
    CONSTRAINT ck_pipeline_lock_holder CHECK (holder_type IN ('RUN','STAGE'))
);

CREATE INDEX idx_pipeline_lock_active ON pipeline_resource_lock (tenant_id, lock_key, released_at_epoch_millis);

CREATE TABLE pipeline_concurrency_policy (
    tenant_id VARCHAR(36) NOT NULL,
    scope VARCHAR(16) NOT NULL,
    scope_key VARCHAR(128) NOT NULL,
    max_active_runs INTEGER NOT NULL DEFAULT 50,
    max_active_stages INTEGER NOT NULL DEFAULT 200,
    weight INTEGER NOT NULL DEFAULT 1,
    version INTEGER NOT NULL DEFAULT 1,
    updated_by VARCHAR(64) NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, scope, scope_key),
    CONSTRAINT ck_pipeline_policy_scope CHECK (scope IN ('TENANT','DEFINITION','GLOBAL')),
    CONSTRAINT ck_pipeline_policy_runs CHECK (max_active_runs > 0),
    CONSTRAINT ck_pipeline_policy_stages CHECK (max_active_stages > 0)
);

CREATE TABLE pipeline_subrun_event (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    parent_run_id VARCHAR(36) NOT NULL,
    parent_stage_run_id VARCHAR(36) NOT NULL,
    sub_run_id VARCHAR(36) NOT NULL,
    state VARCHAR(16) NOT NULL,
    payload_json TEXT NOT NULL,
    claim_token VARCHAR(64),
    claim_expires_at_epoch_millis BIGINT,
    applied_at_epoch_millis BIGINT,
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
);

CREATE INDEX idx_pipeline_subrun_event_due ON pipeline_subrun_event (tenant_id, state, created_at_epoch_millis);

CREATE TABLE pipeline_stage_upstream_artifact_v130_backup AS SELECT * FROM pipeline_stage_upstream_artifact;
DROP TABLE pipeline_stage_upstream_artifact;
CREATE TABLE pipeline_stage_upstream_artifact (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    run_id VARCHAR(36) NOT NULL,
    stage_run_id VARCHAR(36) NOT NULL,
    upstream_stage_run_id VARCHAR(36) NOT NULL,
    artifact_index_id VARCHAR(36) NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_pipeline_upstream_artifact UNIQUE
        (tenant_id, stage_run_id, upstream_stage_run_id, artifact_index_id),
    CONSTRAINT fk_pipeline_upstream_run FOREIGN KEY (tenant_id, run_id)
        REFERENCES pipeline_run (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_pipeline_upstream_stage FOREIGN KEY (tenant_id, stage_run_id)
        REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_pipeline_upstream_source FOREIGN KEY (tenant_id, upstream_stage_run_id)
        REFERENCES pipeline_stage_run (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_pipeline_upstream_artifact FOREIGN KEY (tenant_id, artifact_index_id)
        REFERENCES pipeline_artifact_index (tenant_id, id) ON DELETE CASCADE
);
INSERT INTO pipeline_stage_upstream_artifact SELECT * FROM pipeline_stage_upstream_artifact_v130_backup;
DROP TABLE pipeline_stage_upstream_artifact_v130_backup;
CREATE INDEX idx_pipeline_upstream_run ON pipeline_stage_upstream_artifact (tenant_id, run_id);

CREATE TABLE pipeline_approval_vote (
    tenant_id VARCHAR(36) NOT NULL,
    approval_id VARCHAR(36) NOT NULL,
    approver_id VARCHAR(64) NOT NULL,
    decision VARCHAR(16) NOT NULL,
    comment VARCHAR(512),
    decided_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, approval_id, approver_id),
    CONSTRAINT fk_pipeline_approval_vote FOREIGN KEY (tenant_id, approval_id)
        REFERENCES pipeline_approval (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_pipeline_approval_vote CHECK (decision IN ('APPROVE','REJECT'))
);
