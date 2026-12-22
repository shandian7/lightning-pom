CREATE TABLE command_batch (
    id VARCHAR(36) NOT NULL,
    tenant_id VARCHAR(64) NOT NULL,
    script_id VARCHAR(36) NOT NULL,
    requested_by VARCHAR(64) NOT NULL,
    target_count INT NOT NULL,
    concurrency INT NOT NULL,
    timeout_millis BIGINT NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT command_batch_targets CHECK (target_count BETWEEN 1 AND 200),
    CONSTRAINT command_batch_concurrency CHECK (concurrency BETWEEN 1 AND 10),
    CONSTRAINT command_batch_timeout CHECK (timeout_millis BETWEEN 1 AND 1800000)
);

CREATE TABLE command_batch_target (
    batch_id VARCHAR(36) NOT NULL,
    agent_id VARCHAR(36) NOT NULL,
    run_id VARCHAR(36) NULL,
    error VARCHAR(256) NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (batch_id, agent_id),
    CONSTRAINT command_batch_target_fk FOREIGN KEY (batch_id) REFERENCES command_batch (id) ON DELETE CASCADE
);

CREATE INDEX command_batch_tenant_created ON command_batch (tenant_id, created_at_epoch_millis);

INSERT INTO audit_action (code) VALUES ('command.batch.dispatch');
