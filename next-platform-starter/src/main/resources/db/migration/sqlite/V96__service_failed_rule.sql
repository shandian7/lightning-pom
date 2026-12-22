-- V96: allow SERVICE_FAILED rules on an existing SQLite database (M14-5, T290).
--
-- SQLite cannot drop a CHECK, so the table is rebuilt. Foreign keys are disabled for the rebuild; the child
-- tables keep their rows and their references by name. A fresh database already has the wider CHECK from V72,
-- so this is a no-op in shape there.
CREATE TABLE alert_rule_v96 (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    name VARCHAR(128) NOT NULL,
    rule_type VARCHAR(32) NOT NULL,
    severity VARCHAR(16) NOT NULL,
    enabled BOOLEAN NOT NULL,
    params_json VARCHAR(512) NOT NULL,
    repeat_minutes INTEGER NOT NULL,
    resolve_after_clean INTEGER NOT NULL,
    notify_on_resolve BOOLEAN NOT NULL,
    silent_until_epoch_millis BIGINT NULL,
    created_by VARCHAR(64) NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_by VARCHAR(64) NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_alert_rule_type CHECK (rule_type IN ('AGENT_STALE', 'TRANSFER_STALLED', 'TRANSFER_FAILED', 'BUILD_FAILED', 'RELEASE_FAILED_OR_PARTIAL', 'AGENT_RESOURCE', 'SERVICE_FAILED')),
    CONSTRAINT ck_alert_rule_severity CHECK (severity IN ('INFO', 'WARNING', 'CRITICAL')),
    CONSTRAINT ck_alert_rule_repeat CHECK (repeat_minutes >= 5 AND repeat_minutes <= 1440),
    CONSTRAINT ck_alert_rule_resolve CHECK (resolve_after_clean >= 1 AND resolve_after_clean <= 10)
);
INSERT INTO alert_rule_v96 SELECT * FROM alert_rule;
DROP TABLE alert_rule;
ALTER TABLE alert_rule_v96 RENAME TO alert_rule;
CREATE UNIQUE INDEX uq_alert_rule_name ON alert_rule (tenant_id, name);
CREATE INDEX idx_alert_rule_updated ON alert_rule (tenant_id, updated_at_epoch_millis);
