-- V116: encrypted, leased work between control-plane instances. Commands never travel in plaintext.

CREATE TABLE agent_session_task (
    id VARCHAR(36) NOT NULL,
    tenant_id VARCHAR(36) NOT NULL,
    agent_id VARCHAR(36) NOT NULL,
    task_type VARCHAR(16) NOT NULL,
    origin_instance_id VARCHAR(64) NOT NULL,
    target_instance_id VARCHAR(64) NOT NULL,
    session_id VARCHAR(64) NOT NULL,
    generation BIGINT NOT NULL,
    state VARCHAR(16) NOT NULL,
    priority INTEGER NOT NULL,
    payload_ciphertext TEXT NOT NULL,
    payload_key_version INTEGER NOT NULL,
    result_ciphertext TEXT,
    result_key_version INTEGER,
    failure_kind VARCHAR(32),
    created_at_epoch_millis BIGINT NOT NULL,
    due_at_epoch_millis BIGINT NOT NULL,
    lease_until_epoch_millis BIGINT,
    finished_at_epoch_millis BIGINT,
    PRIMARY KEY (id),
    CONSTRAINT ck_agent_session_task_type CHECK (task_type IN ('DISPATCH', 'DISCONNECT')),
    CONSTRAINT ck_agent_session_task_state
        CHECK (state IN ('PENDING', 'LEASED', 'SUCCEEDED', 'FAILED', 'CANCELLED')),
    CONSTRAINT ck_agent_session_task_failure
        CHECK (failure_kind IS NULL OR failure_kind IN ('AGENT_UNREACHABLE', 'COMMAND_TIMED_OUT', 'RESULT_LOST', 'ERROR'))
);

CREATE INDEX idx_agent_session_task_owner_due
    ON agent_session_task (target_instance_id, state, priority, due_at_epoch_millis);
CREATE INDEX idx_agent_session_task_origin_done
    ON agent_session_task (origin_instance_id, state, finished_at_epoch_millis);
CREATE INDEX idx_agent_session_task_agent_age
    ON agent_session_task (tenant_id, agent_id, created_at_epoch_millis);
