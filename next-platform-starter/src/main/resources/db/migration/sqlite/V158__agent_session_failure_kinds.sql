-- V158: a machine's refusal is its own outcome, not a timeout.
--
-- The cluster queue used to carry four failure kinds, none of which a refusal could use: the owner's
-- dispatcher let CommandRefusedException and AgentPolicyUnsupportedException escape, the task row never
-- reached a terminal state, and the origin (whose wait is shorter than the lease) recorded the answer as
-- COMMAND_TIMED_OUT. These two kinds let the owner write the machine's own answer down, and the origin maps
-- them back to the exceptions the local path already throws.
--
-- SQLite cannot alter a CHECK, so the table is rebuilt in the shape every other rebuild in this tree uses
-- (V11, V43, V91): create, copy, drop, rename, recreate the indexes.

CREATE TABLE agent_session_task_next (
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
        CHECK (failure_kind IS NULL OR failure_kind IN (
            'AGENT_UNREACHABLE', 'COMMAND_TIMED_OUT', 'RESULT_LOST', 'ERROR', 'REFUSED', 'POLICY_UNSUPPORTED'))
);

INSERT INTO agent_session_task_next (
    id, tenant_id, agent_id, task_type, origin_instance_id, target_instance_id, session_id, generation,
    state, priority, payload_ciphertext, payload_key_version, result_ciphertext, result_key_version,
    failure_kind, created_at_epoch_millis, due_at_epoch_millis, lease_until_epoch_millis,
    finished_at_epoch_millis)
SELECT
    id, tenant_id, agent_id, task_type, origin_instance_id, target_instance_id, session_id, generation,
    state, priority, payload_ciphertext, payload_key_version, result_ciphertext, result_key_version,
    failure_kind, created_at_epoch_millis, due_at_epoch_millis, lease_until_epoch_millis,
    finished_at_epoch_millis
FROM agent_session_task;

DROP TABLE agent_session_task;

ALTER TABLE agent_session_task_next RENAME TO agent_session_task;

CREATE INDEX idx_agent_session_task_owner_due
    ON agent_session_task (target_instance_id, state, priority, due_at_epoch_millis);
CREATE INDEX idx_agent_session_task_origin_done
    ON agent_session_task (origin_instance_id, state, finished_at_epoch_millis);
CREATE INDEX idx_agent_session_task_agent_age
    ON agent_session_task (tenant_id, agent_id, created_at_epoch_millis);
