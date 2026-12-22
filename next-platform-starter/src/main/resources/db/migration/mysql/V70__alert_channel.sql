-- V70: alert channels (M9-1, T252).
--
-- One row per channel per tenant. The config is one sealed envelope (email password and webhook URL both
-- carry secrets), and the CHECK lines are one per constraint because BoundedColumnInventoryTest reads them
-- line by line.

CREATE TABLE alert_channel (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    name VARCHAR(128) NOT NULL COLLATE utf8mb4_bin,
    kind VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    provider VARCHAR(16) NULL COLLATE utf8mb4_bin,
    endpoint_hint VARCHAR(300) NOT NULL COLLATE utf8mb4_bin,
    config_ciphertext TEXT NOT NULL,
    key_version INTEGER NOT NULL,
    enabled BOOLEAN NOT NULL,
    created_by VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_by VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_alert_channel_kind CHECK (kind IN ('EMAIL', 'WEBHOOK')),
    CONSTRAINT ck_alert_channel_provider CHECK (provider IS NULL OR provider IN ('GENERIC', 'DINGTALK', 'WECOM')),
    CONSTRAINT ck_alert_channel_shape CHECK ((kind = 'WEBHOOK' AND provider IS NOT NULL) OR (kind = 'EMAIL' AND provider IS NULL)),
    CONSTRAINT ck_alert_channel_key_version CHECK (key_version >= 1)
) ENGINE = InnoDB;

CREATE UNIQUE INDEX uq_alert_channel_name ON alert_channel (tenant_id, name);
