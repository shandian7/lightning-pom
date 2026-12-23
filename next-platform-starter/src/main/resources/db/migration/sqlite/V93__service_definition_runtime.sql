-- V93: constant-service definitions and runtime mirrors (M14-1, T286). The same two tables as MySQL; SQLite
-- needs no engine suffix. No foreign key is declared: a definition delete and a late runtime report can cross,
-- and the report remains evidence rather than an orphan. No unique name index yet: M14-1 has no writer that
-- could witness a collision, and ConstraintIndexInventoryTest refuses a unique object without one.

CREATE TABLE service_definition (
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
    CONSTRAINT ck_service_definition_version CHECK (version >= 1)
);

CREATE INDEX idx_service_definition_agent ON service_definition (tenant_id, agent_id);

CREATE TABLE service_runtime (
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
    PRIMARY KEY (tenant_id, service_id),
    CONSTRAINT ck_service_runtime_desired CHECK (desired_state IN ('RUNNING', 'STOPPED')),
    CONSTRAINT ck_service_runtime_actual CHECK (actual_state IN ('STARTING', 'RUNNING', 'STOPPING', 'STOPPED', 'FAILED')),
    CONSTRAINT ck_service_runtime_restart_count CHECK (restart_count >= 0),
    CONSTRAINT ck_service_runtime_definition_version CHECK (definition_version >= 1)
);

CREATE INDEX idx_service_runtime_agent ON service_runtime (tenant_id, agent_id);
