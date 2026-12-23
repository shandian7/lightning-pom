-- V123: tenant-scoped cron and signed webhook triggers for pipelines.

CREATE TABLE pipeline_trigger (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    definition_id VARCHAR(36) NOT NULL,
    kind VARCHAR(8) NOT NULL,
    cron_expression VARCHAR(128),
    timezone VARCHAR(64),
    secret_ciphertext TEXT,
    secret_key_version VARCHAR(64),
    enabled INTEGER NOT NULL DEFAULT 1,
    next_fire_at_epoch_millis BIGINT,
    last_fired_at_epoch_millis BIGINT,
    last_missed_at_epoch_millis BIGINT,
    min_interval_seconds INTEGER NOT NULL DEFAULT 0,
    claim_token VARCHAR(64),
    claim_expires_at_epoch_millis BIGINT,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT uq_pipeline_trigger_kind UNIQUE (tenant_id, definition_id, kind),
    CONSTRAINT fk_pipeline_trigger_definition FOREIGN KEY (tenant_id, definition_id)
        REFERENCES pipeline_definition (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_pipeline_trigger_kind CHECK (kind IN ('CRON', 'HOOK')),
    CONSTRAINT ck_pipeline_trigger_cron CHECK (
        kind <> 'CRON' OR (cron_expression IS NOT NULL AND timezone IS NOT NULL AND next_fire_at_epoch_millis IS NOT NULL)
    ),
    CONSTRAINT ck_pipeline_trigger_secret CHECK (
        kind <> 'HOOK' OR (secret_ciphertext IS NOT NULL AND secret_key_version IS NOT NULL)
    ),
    CONSTRAINT ck_pipeline_trigger_interval CHECK (min_interval_seconds BETWEEN 0 AND 86400)
);

CREATE UNIQUE INDEX uq_pipeline_trigger_id ON pipeline_trigger (id);

CREATE INDEX idx_pipeline_trigger_due ON pipeline_trigger (enabled, kind, next_fire_at_epoch_millis);

CREATE TABLE pipeline_trigger_request (
    tenant_id VARCHAR(36) NOT NULL,
    trigger_id VARCHAR(36) NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    timestamp_epoch_millis BIGINT NOT NULL,
    body_sha256 VARCHAR(64) NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, trigger_id, idempotency_key),
    CONSTRAINT fk_pipeline_trigger_request FOREIGN KEY (tenant_id, trigger_id)
        REFERENCES pipeline_trigger (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_pipeline_trigger_request_hash CHECK (length(body_sha256) = 64)
);

CREATE INDEX idx_pipeline_trigger_request_created ON pipeline_trigger_request (created_at_epoch_millis);

INSERT INTO audit_action (code) VALUES ('pipeline.trigger.create');
INSERT INTO audit_action (code) VALUES ('pipeline.trigger.update');
INSERT INTO audit_action (code) VALUES ('pipeline.trigger.delete');
INSERT INTO audit_action (code) VALUES ('pipeline.trigger.missed');
