-- V70: alert channels (M9-1, T252).
--
-- One row per channel per tenant. The config is one sealed envelope (email password and webhook URL both
-- carry secrets), and the CHECK lines are one per constraint because BoundedColumnInventoryTest reads them
-- line by line.

CREATE TABLE alert_channel (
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
    CONSTRAINT ck_alert_channel_provider CHECK (provider IS NULL OR provider IN ('GENERIC', 'DINGTALK', 'WECOM')),
    CONSTRAINT ck_alert_channel_shape CHECK ((kind = 'WEBHOOK' AND provider IS NOT NULL) OR (kind = 'EMAIL' AND provider IS NULL)),
    CONSTRAINT ck_alert_channel_key_version CHECK (key_version >= 1)
);

CREATE UNIQUE INDEX uq_alert_channel_name ON alert_channel (tenant_id, name);
