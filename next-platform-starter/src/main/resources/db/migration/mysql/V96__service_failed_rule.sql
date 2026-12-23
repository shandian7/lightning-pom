-- V96: allow SERVICE_FAILED rules on an existing database (M14-5, T290).
ALTER TABLE alert_rule DROP CHECK ck_alert_rule_type;
ALTER TABLE alert_rule ADD CONSTRAINT ck_alert_rule_type CHECK (rule_type IN ('AGENT_STALE', 'TRANSFER_STALLED', 'TRANSFER_FAILED', 'BUILD_FAILED', 'RELEASE_FAILED_OR_PARTIAL', 'AGENT_RESOURCE', 'SERVICE_FAILED'));
