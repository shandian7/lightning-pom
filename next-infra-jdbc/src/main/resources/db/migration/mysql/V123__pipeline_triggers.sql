-- V123: tenant-scoped cron and signed webhook triggers for pipelines.

CREATE TABLE pipeline_trigger (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    definition_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    kind VARCHAR(8) NOT NULL COLLATE utf8mb4_bin,
    cron_expression VARCHAR(128) NULL COLLATE utf8mb4_bin,
    timezone VARCHAR(64) NULL COLLATE utf8mb4_bin,
    secret_ciphertext LONGTEXT NULL,
    secret_key_version VARCHAR(64) NULL COLLATE utf8mb4_bin,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    next_fire_at_epoch_millis BIGINT NULL,
    last_fired_at_epoch_millis BIGINT NULL,
    last_missed_at_epoch_millis BIGINT NULL,
    min_interval_seconds INTEGER NOT NULL DEFAULT 0,
    claim_token VARCHAR(64) NULL COLLATE utf8mb4_bin,
    claim_expires_at_epoch_millis BIGINT NULL,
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
) ENGINE = InnoDB;

CREATE UNIQUE INDEX uq_pipeline_trigger_id ON pipeline_trigger (id);

CREATE INDEX idx_pipeline_trigger_due ON pipeline_trigger (enabled, kind, next_fire_at_epoch_millis);

CREATE TABLE pipeline_trigger_request (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    trigger_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    idempotency_key VARCHAR(128) NOT NULL COLLATE utf8mb4_bin,
    timestamp_epoch_millis BIGINT NOT NULL,
    body_sha256 VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    created_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, trigger_id, idempotency_key),
    CONSTRAINT fk_pipeline_trigger_request FOREIGN KEY (tenant_id, trigger_id)
        REFERENCES pipeline_trigger (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_pipeline_trigger_request_hash CHECK (length(body_sha256) = 64)
) ENGINE = InnoDB;

CREATE INDEX idx_pipeline_trigger_request_created ON pipeline_trigger_request (created_at_epoch_millis);

INSERT INTO audit_action (code) VALUES ('pipeline.trigger.create');
INSERT INTO audit_action (code) VALUES ('pipeline.trigger.update');
INSERT INTO audit_action (code) VALUES ('pipeline.trigger.delete');
INSERT INTO audit_action (code) VALUES ('pipeline.trigger.missed');
