-- V93: constant-service definitions and runtime mirrors (M14-1, T286).
--
-- service_definition is the control plane's truth; the agent caches the last frame it accepted. M14-1 fixes the
-- shape (run mode, launch fields, restart policy, auto-start, log quota, version) while M14-2 owns the three
-- launchers. environment_ciphertext is the same AES-GCM envelope every other secret uses; the key version is
-- stored beside it, and the frame carries the opened values only to the agent.
--
-- service_runtime is the control plane's mirror of what the agent last reported. It has no foreign key on
-- purpose: a definition delete and a late runtime report can cross, and the report is still evidence for the
-- history rather than an orphan that must be rejected. M14-3 owns the API and the reconciliation rules.
--
-- No unique index on (tenant_id, agent_id, name) yet: M14-1 has no writer that could be a witness, and a unique
-- object without a collision witness is exactly what ConstraintIndexInventoryTest refuses. M14-3 adds it with
-- the service store.

CREATE TABLE service_definition (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    agent_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    name VARCHAR(128) NOT NULL COLLATE utf8mb4_bin,
    run_mode VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    main_class VARCHAR(255) NULL,
    jvm_args VARCHAR(2048) NULL,
    args VARCHAR(4096) NULL,
    command TEXT NULL,
    script_id VARCHAR(36) NULL COLLATE utf8mb4_bin,
    working_directory VARCHAR(512) NOT NULL,
    environment_ciphertext TEXT NULL,
    environment_key_version INTEGER NULL,
    restart_policy VARCHAR(16) NOT NULL,
    auto_start INTEGER NOT NULL,
    log_max_bytes BIGINT NOT NULL,
    log_keep_files INTEGER NOT NULL,
    version BIGINT NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    created_by VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    updated_at_epoch_millis BIGINT NOT NULL,
    updated_by VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_service_definition_run_mode CHECK (run_mode IN ('JAR', 'FILE', 'SCRIPT')),
    CONSTRAINT ck_service_definition_restart CHECK (restart_policy IN ('ON_FAILURE', 'ALWAYS', 'NEVER')),
    CONSTRAINT ck_service_definition_log_bytes CHECK (log_max_bytes >= 1024),
    CONSTRAINT ck_service_definition_log_files CHECK (log_keep_files BETWEEN 1 AND 50),
    CONSTRAINT ck_service_definition_version CHECK (version >= 1)
) ENGINE = InnoDB;

CREATE INDEX idx_service_definition_agent ON service_definition (tenant_id, agent_id);

CREATE TABLE service_runtime (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    service_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    agent_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    desired_state VARCHAR(16) NOT NULL,
    actual_state VARCHAR(16) NOT NULL,
    pid BIGINT NULL,
    exit_code INTEGER NULL,
    restart_count INTEGER NOT NULL,
    crash_timestamps TEXT NULL,
    last_error VARCHAR(512) NULL,
    reported_at_epoch_millis BIGINT NOT NULL,
    definition_version BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, service_id),
    CONSTRAINT ck_service_runtime_desired CHECK (desired_state IN ('RUNNING', 'STOPPED')),
    CONSTRAINT ck_service_runtime_actual CHECK (actual_state IN ('STARTING', 'RUNNING', 'STOPPING', 'STOPPED', 'FAILED')),
    CONSTRAINT ck_service_runtime_restart_count CHECK (restart_count >= 0),
    CONSTRAINT ck_service_runtime_definition_version CHECK (definition_version >= 1)
) ENGINE = InnoDB;

CREATE INDEX idx_service_runtime_agent ON service_runtime (tenant_id, agent_id);
