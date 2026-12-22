-- V97: opt-in service probes and a health mirror (M15-1, T293). SQLite cannot add a CHECK to an existing
-- table, so both service tables and the alert-rule table are rebuilt under their historical names. No foreign
-- key points at the two service tables; alert_rule has children, which is why its rebuild follows V96 exactly.
--
-- Every existing definition becomes probe_kind NONE with a null target, and every existing runtime row becomes
-- health UNKNOWN: the first read says "nobody asked", not "healthy".

CREATE TABLE service_definition_v97 (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    agent_id VARCHAR(36) NOT NULL,
    name VARCHAR(128) NOT NULL,
    run_mode VARCHAR(16) NOT NULL,
    main_class VARCHAR(255) NULL,
    jvm_args VARCHAR(2048) NULL,
    args VARCHAR(4096) NULL,
    command TEXT NULL,
    script_id VARCHAR(36) NULL,
    working_directory VARCHAR(512) NOT NULL,
    environment_ciphertext TEXT NULL,
    environment_key_version INTEGER NULL,
    restart_policy VARCHAR(16) NOT NULL,
    auto_start INTEGER NOT NULL,
    log_max_bytes BIGINT NOT NULL,
    log_keep_files INTEGER NOT NULL,
    probe_kind VARCHAR(16) NOT NULL DEFAULT 'NONE',
    probe_port INTEGER NULL,
    probe_path VARCHAR(256) NULL,
    probe_interval_seconds INTEGER NOT NULL DEFAULT 30,
    probe_failure_threshold INTEGER NOT NULL DEFAULT 3,
    version BIGINT NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    created_by VARCHAR(64) NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    updated_by VARCHAR(64) NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_service_definition_run_mode CHECK (run_mode IN ('JAR', 'FILE', 'SCRIPT')),
    CONSTRAINT ck_service_definition_restart CHECK (restart_policy IN ('ON_FAILURE', 'ALWAYS', 'NEVER')),
    CONSTRAINT ck_service_definition_log_bytes CHECK (log_max_bytes >= 1024),
    CONSTRAINT ck_service_definition_log_files CHECK (log_keep_files BETWEEN 1 AND 50),
    CONSTRAINT ck_service_definition_probe_kind CHECK (probe_kind IN ('NONE', 'TCP', 'HTTP')),
    CONSTRAINT ck_service_definition_probe_port CHECK (probe_port IS NULL OR probe_port BETWEEN 1 AND 65535),
    CONSTRAINT ck_service_definition_probe_interval CHECK (probe_interval_seconds BETWEEN 5 AND 300),
    CONSTRAINT ck_service_definition_probe_threshold CHECK (probe_failure_threshold BETWEEN 1 AND 10),
    CONSTRAINT ck_service_definition_probe_shape CHECK (
        (probe_kind = 'NONE' AND probe_port IS NULL AND probe_path IS NULL)
        OR (probe_kind = 'TCP' AND probe_port IS NOT NULL AND probe_path IS NULL)
        OR (probe_kind = 'HTTP' AND probe_port IS NOT NULL AND probe_path IS NOT NULL)
    ),
    CONSTRAINT ck_service_definition_version CHECK (version >= 1)
);

INSERT INTO service_definition_v97 (
    tenant_id, id, agent_id, name, run_mode, main_class, jvm_args, args, command, script_id,
    working_directory, environment_ciphertext, environment_key_version, restart_policy, auto_start,
    log_max_bytes, log_keep_files, probe_kind, probe_port, probe_path, probe_interval_seconds,
    probe_failure_threshold, version, created_at_epoch_millis, created_by, updated_at_epoch_millis, updated_by)
SELECT tenant_id, id, agent_id, name, run_mode, main_class, jvm_args, args, command, script_id,
    working_directory, environment_ciphertext, environment_key_version, restart_policy, auto_start,
    log_max_bytes, log_keep_files, 'NONE', NULL, NULL, 30, 3, version, created_at_epoch_millis, created_by,
    updated_at_epoch_millis, updated_by
FROM service_definition;

DROP TABLE service_definition;
ALTER TABLE service_definition_v97 RENAME TO service_definition;
CREATE UNIQUE INDEX uq_service_definition_name ON service_definition (tenant_id, agent_id, name);
CREATE INDEX idx_service_definition_agent ON service_definition (tenant_id, agent_id);

CREATE TABLE service_runtime_v97 (
    tenant_id VARCHAR(36) NOT NULL,
    service_id VARCHAR(36) NOT NULL,
    agent_id VARCHAR(36) NOT NULL,
    desired_state VARCHAR(16) NOT NULL,
    actual_state VARCHAR(16) NOT NULL,
    pid BIGINT NULL,
    exit_code INTEGER NULL,
    restart_count INTEGER NOT NULL,
    crash_timestamps TEXT NULL,
    last_error VARCHAR(512) NULL,
    reported_at_epoch_millis BIGINT NOT NULL,
    definition_version BIGINT NOT NULL,
    health VARCHAR(16) NOT NULL DEFAULT 'UNKNOWN',
    probe_error VARCHAR(512) NULL,
    PRIMARY KEY (tenant_id, service_id),
    CONSTRAINT ck_service_runtime_desired CHECK (desired_state IN ('RUNNING', 'STOPPED')),
    CONSTRAINT ck_service_runtime_actual CHECK (actual_state IN ('STARTING', 'RUNNING', 'STOPPING', 'STOPPED', 'FAILED')),
    CONSTRAINT ck_service_runtime_restart_count CHECK (restart_count >= 0),
    CONSTRAINT ck_service_runtime_definition_version CHECK (definition_version >= 1),
    CONSTRAINT ck_service_runtime_health CHECK (health IN ('UNKNOWN', 'HEALTHY', 'UNHEALTHY'))
);

INSERT INTO service_runtime_v97 (
    tenant_id, service_id, agent_id, desired_state, actual_state, pid, exit_code, restart_count,
    crash_timestamps, last_error, reported_at_epoch_millis, definition_version, health, probe_error)
SELECT tenant_id, service_id, agent_id, desired_state, actual_state, pid, exit_code, restart_count,
    crash_timestamps, last_error, reported_at_epoch_millis, definition_version, 'UNKNOWN', NULL
FROM service_runtime;

DROP TABLE service_runtime;
ALTER TABLE service_runtime_v97 RENAME TO service_runtime;
CREATE INDEX idx_service_runtime_agent ON service_runtime (tenant_id, agent_id);

CREATE TABLE alert_rule_v97 (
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
    CONSTRAINT ck_alert_rule_type CHECK (rule_type IN ('AGENT_STALE', 'TRANSFER_STALLED', 'TRANSFER_FAILED', 'BUILD_FAILED', 'RELEASE_FAILED_OR_PARTIAL', 'AGENT_RESOURCE', 'SERVICE_FAILED', 'SERVICE_UNHEALTHY')),
    CONSTRAINT ck_alert_rule_severity CHECK (severity IN ('INFO', 'WARNING', 'CRITICAL')),
    CONSTRAINT ck_alert_rule_repeat CHECK (repeat_minutes >= 5 AND repeat_minutes <= 1440),
    CONSTRAINT ck_alert_rule_resolve CHECK (resolve_after_clean >= 1 AND resolve_after_clean <= 10)
);
INSERT INTO alert_rule_v97 SELECT * FROM alert_rule;
DROP TABLE alert_rule;
ALTER TABLE alert_rule_v97 RENAME TO alert_rule;
CREATE UNIQUE INDEX uq_alert_rule_name ON alert_rule (tenant_id, name);
CREATE INDEX idx_alert_rule_updated ON alert_rule (tenant_id, updated_at_epoch_millis);
