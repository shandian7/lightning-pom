-- V97: opt-in service probes and a health mirror (M15-1, T293).
--
-- A probe is part of the definition because it is versioned with it and must survive an offline agent; the
-- health is part of the runtime mirror because it is evidence the agent last reported. NONE normalizes the
-- target away, so every existing row stays valid and reads as "no probe".
--
-- One column per ALTER: the schema-parity reader credits one column per ADD COLUMN statement, and a combined
-- clause would make MySQL's column list look shorter than SQLite's rebuilt table.
--
-- SERVICE_UNHEALTHY is a new steady-state rule type. The alert CHECK is widened here in the same migration
-- that makes the state observable; a rule type that no build could store would be a dead branch.

ALTER TABLE service_definition ADD COLUMN probe_kind VARCHAR(16) NOT NULL DEFAULT 'NONE' COLLATE utf8mb4_bin;
ALTER TABLE service_definition ADD COLUMN probe_port INTEGER NULL;
ALTER TABLE service_definition ADD COLUMN probe_path VARCHAR(256) NULL;
ALTER TABLE service_definition ADD COLUMN probe_interval_seconds INTEGER NOT NULL DEFAULT 30;
ALTER TABLE service_definition ADD COLUMN probe_failure_threshold INTEGER NOT NULL DEFAULT 3;

ALTER TABLE service_definition
    ADD CONSTRAINT ck_service_definition_probe_kind CHECK (probe_kind IN ('NONE', 'TCP', 'HTTP'));
ALTER TABLE service_definition
    ADD CONSTRAINT ck_service_definition_probe_port CHECK (probe_port IS NULL OR probe_port BETWEEN 1 AND 65535);
ALTER TABLE service_definition
    ADD CONSTRAINT ck_service_definition_probe_interval CHECK (probe_interval_seconds BETWEEN 5 AND 300);
ALTER TABLE service_definition
    ADD CONSTRAINT ck_service_definition_probe_threshold CHECK (probe_failure_threshold BETWEEN 1 AND 10);
ALTER TABLE service_definition
    ADD CONSTRAINT ck_service_definition_probe_shape CHECK (
        (probe_kind = 'NONE' AND probe_port IS NULL AND probe_path IS NULL)
        OR (probe_kind = 'TCP' AND probe_port IS NOT NULL AND probe_path IS NULL)
        OR (probe_kind = 'HTTP' AND probe_port IS NOT NULL AND probe_path IS NOT NULL)
    );

ALTER TABLE service_runtime ADD COLUMN health VARCHAR(16) NOT NULL DEFAULT 'UNKNOWN' COLLATE utf8mb4_bin;
ALTER TABLE service_runtime ADD COLUMN probe_error VARCHAR(512) NULL;
ALTER TABLE service_runtime
    ADD CONSTRAINT ck_service_runtime_health CHECK (health IN ('UNKNOWN', 'HEALTHY', 'UNHEALTHY'));

ALTER TABLE alert_rule DROP CHECK ck_alert_rule_type;
ALTER TABLE alert_rule ADD CONSTRAINT ck_alert_rule_type CHECK (rule_type IN ('AGENT_STALE', 'TRANSFER_STALLED', 'TRANSFER_FAILED', 'BUILD_FAILED', 'RELEASE_FAILED_OR_PARTIAL', 'AGENT_RESOURCE', 'SERVICE_FAILED', 'SERVICE_UNHEALTHY'));
