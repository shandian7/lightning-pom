CREATE TABLE command_batch (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    tenant_id VARCHAR(64) NOT NULL,
    script_id VARCHAR(36) NOT NULL,
    requested_by VARCHAR(64) NOT NULL,
    target_count INT NOT NULL CHECK (target_count BETWEEN 1 AND 200),
    concurrency INT NOT NULL CHECK (concurrency BETWEEN 1 AND 10),
    timeout_millis BIGINT NOT NULL CHECK (timeout_millis BETWEEN 1 AND 1800000),
    created_at_epoch_millis BIGINT NOT NULL
);

CREATE TABLE command_batch_target (
    batch_id VARCHAR(36) NOT NULL,
    agent_id VARCHAR(36) NOT NULL,
    run_id VARCHAR(36) NULL,
    error VARCHAR(256) NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (batch_id, agent_id),
    FOREIGN KEY (batch_id) REFERENCES command_batch (id) ON DELETE CASCADE
);

CREATE INDEX command_batch_tenant_created ON command_batch (tenant_id, created_at_epoch_millis);

INSERT INTO audit_action (code) VALUES ('command.batch.dispatch');
