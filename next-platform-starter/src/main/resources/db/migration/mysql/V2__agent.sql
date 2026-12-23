-- V2: enrolled machines.
--
-- An agent row is created by redeeming an enrollment code and rotating its key means a fresh code:
-- the public key lives on the agent row so "who may present this key" has exactly one answer.

CREATE TABLE agent (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    name VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    public_key VARCHAR(256) NOT NULL COLLATE utf8mb4_bin,
    agent_version VARCHAR(32) NOT NULL COLLATE utf8mb4_bin,
    enrolled_at_epoch_millis BIGINT NOT NULL,
    last_seen_at_epoch_millis BIGINT NOT NULL,
    revoked_at_epoch_millis BIGINT NULL,
    PRIMARY KEY (tenant_id, id)
) ENGINE = InnoDB;

CREATE UNIQUE INDEX uq_agent_name ON agent (tenant_id, name);

-- Identity is resolved from a presented public key before any tenant context exists, so one key may
-- belong to at most one agent in the whole system.

CREATE UNIQUE INDEX uq_agent_public_key ON agent (public_key);
