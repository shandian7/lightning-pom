-- V115: one authoritative websocket route per agent, fenced by revocation epoch and generation.

ALTER TABLE agent
    ADD COLUMN revocation_epoch BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN active_session_id VARCHAR(64) NULL COLLATE utf8mb4_bin,
    ADD COLUMN active_session_owner_instance_id VARCHAR(64) NULL COLLATE utf8mb4_bin,
    ADD COLUMN active_session_generation BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN active_session_state VARCHAR(16) NULL COLLATE utf8mb4_bin,
    ADD COLUMN active_session_lease_until_epoch_millis BIGINT NULL,
    ADD CONSTRAINT ck_agent_session_state
        CHECK (active_session_state IN ('PENDING', 'ACTIVE', 'REVOKED', 'CLOSED'));

CREATE INDEX idx_agent_session_owner
    ON agent (active_session_owner_instance_id, active_session_state, active_session_lease_until_epoch_millis);
