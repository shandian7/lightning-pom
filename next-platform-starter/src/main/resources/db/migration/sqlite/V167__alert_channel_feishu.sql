-- V167: allow the Feishu (Lark) bot webhook as a channel provider. SQLite cannot alter a CHECK in place, so
-- the table is rebuilt with the widened provider list and the same columns and constraints it had in V70.
CREATE TABLE alert_channel_v167 (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    name VARCHAR(128) NOT NULL,
    kind VARCHAR(16) NOT NULL,
    provider VARCHAR(16) NULL,
    endpoint_hint VARCHAR(300) NOT NULL,
    config_ciphertext TEXT NOT NULL,
    key_version INTEGER NOT NULL,
    enabled BOOLEAN NOT NULL,
    created_by VARCHAR(64) NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_by VARCHAR(64) NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_alert_channel_kind CHECK (kind IN ('EMAIL', 'WEBHOOK')),
    CONSTRAINT ck_alert_channel_provider CHECK (provider IS NULL OR provider IN ('GENERIC', 'DINGTALK', 'WECOM', 'FEISHU')),
    CONSTRAINT ck_alert_channel_shape CHECK ((kind = 'WEBHOOK' AND provider IS NOT NULL) OR (kind = 'EMAIL' AND provider IS NULL)),
    CONSTRAINT ck_alert_channel_key_version CHECK (key_version >= 1)
);
INSERT INTO alert_channel_v167 SELECT tenant_id, id, name, kind, provider, endpoint_hint, config_ciphertext,
       key_version, enabled, created_by, created_at_epoch_millis, updated_by, updated_at_epoch_millis FROM alert_channel;
DROP TABLE alert_channel;
ALTER TABLE alert_channel_v167 RENAME TO alert_channel;
CREATE UNIQUE INDEX uq_alert_channel_name ON alert_channel (tenant_id, name);
