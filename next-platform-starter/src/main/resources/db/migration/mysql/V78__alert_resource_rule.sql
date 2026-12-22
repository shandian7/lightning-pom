-- V78: allow AGENT_RESOURCE rules on an existing database (M10-3, T261).
ALTER TABLE alert_rule DROP CHECK ck_alert_rule_type;
ALTER TABLE alert_rule ADD CONSTRAINT ck_alert_rule_type CHECK (rule_type IN ('AGENT_STALE', 'TRANSFER_STALLED', 'TRANSFER_FAILED', 'BUILD_FAILED', 'RELEASE_FAILED_OR_PARTIAL', 'AGENT_RESOURCE'));
