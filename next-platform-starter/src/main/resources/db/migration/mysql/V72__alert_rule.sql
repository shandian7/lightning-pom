-- V72: alert rules, their owners and their channel routing (M9-2, T253).
--
-- A rule row carries the typed parameters as one compact string because the evaluator always reads the whole
-- row; the join tables carry the two lists that are written in the same transaction. The FKs are named so a
-- deleted rule cannot leave routing behind.

CREATE TABLE alert_rule (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    name VARCHAR(128) NOT NULL COLLATE utf8mb4_bin,
    rule_type VARCHAR(32) NOT NULL COLLATE utf8mb4_bin,
    severity VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    enabled BOOLEAN NOT NULL,
    params_json VARCHAR(512) NOT NULL COLLATE utf8mb4_bin,
    repeat_minutes INTEGER NOT NULL,
    resolve_after_clean INTEGER NOT NULL,
    notify_on_resolve BOOLEAN NOT NULL,
    silent_until_epoch_millis BIGINT NULL,
    created_by VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_by VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_alert_rule_type CHECK (rule_type IN ('AGENT_STALE', 'TRANSFER_STALLED', 'TRANSFER_FAILED', 'BUILD_FAILED', 'RELEASE_FAILED_OR_PARTIAL', 'AGENT_RESOURCE', 'SERVICE_FAILED')),
    CONSTRAINT ck_alert_rule_severity CHECK (severity IN ('INFO', 'WARNING', 'CRITICAL')),
    CONSTRAINT ck_alert_rule_repeat CHECK (repeat_minutes >= 5 AND repeat_minutes <= 1440),
    CONSTRAINT ck_alert_rule_resolve CHECK (resolve_after_clean >= 1 AND resolve_after_clean <= 10)
) ENGINE = InnoDB;

CREATE UNIQUE INDEX uq_alert_rule_name ON alert_rule (tenant_id, name);
CREATE INDEX idx_alert_rule_updated ON alert_rule (tenant_id, updated_at_epoch_millis);

CREATE TABLE alert_rule_owner (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    rule_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    user_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    PRIMARY KEY (rule_id, user_id),
    CONSTRAINT fk_alert_rule_owner_rule FOREIGN KEY (tenant_id, rule_id) REFERENCES alert_rule (tenant_id, id) ON DELETE CASCADE
) ENGINE = InnoDB;

CREATE TABLE alert_rule_channel (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    rule_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    channel_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    PRIMARY KEY (rule_id, channel_id),
    CONSTRAINT fk_alert_rule_channel_rule FOREIGN KEY (tenant_id, rule_id) REFERENCES alert_rule (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_alert_rule_channel_channel FOREIGN KEY (tenant_id, channel_id) REFERENCES alert_channel (tenant_id, id)
) ENGINE = InnoDB;

CREATE INDEX idx_alert_rule_channel_channel ON alert_rule_channel (tenant_id, channel_id);
