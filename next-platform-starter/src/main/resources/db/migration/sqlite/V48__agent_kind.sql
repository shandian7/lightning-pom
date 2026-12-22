-- V48: the agent table learns a subject kind (T222, roadmap M7-2).
--
-- A build runner is the same kind of thing as an agent for identity's sake: it enrolls with a code, its key
-- signs the session handshake, and its roster row is what the audit chain points at. It is a different kind of
-- thing for every frame after the handshake - a runner takes build sessions, not command dispatch - so the
-- table carries which one a row is. SQLite cannot alter a CHECK in place, so the table is rebuilt under its
-- own name; no index touches the new column, so there is nothing to re-create beyond the table itself.

ALTER TABLE agent RENAME TO agent_pre_v48;

CREATE TABLE agent (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    name VARCHAR(64) NOT NULL,
    public_key VARCHAR(256) NOT NULL,
    agent_version VARCHAR(32) NOT NULL,
    enrolled_at_epoch_millis BIGINT NOT NULL,
    last_seen_at_epoch_millis BIGINT NOT NULL,
    revoked_at_epoch_millis BIGINT,
    kind VARCHAR(16) NOT NULL DEFAULT 'AGENT',
    running_commands_advertised INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_agent_kind CHECK (kind IN ('AGENT', 'RUNNER'))
);

INSERT INTO agent (tenant_id, id, name, public_key, agent_version, enrolled_at_epoch_millis,
                   last_seen_at_epoch_millis, revoked_at_epoch_millis, kind, running_commands_advertised)
SELECT tenant_id, id, name, public_key, agent_version, enrolled_at_epoch_millis,
       last_seen_at_epoch_millis, revoked_at_epoch_millis, 'AGENT', running_commands_advertised
FROM agent_pre_v48;

DROP TABLE agent_pre_v48;

CREATE UNIQUE INDEX uq_agent_name ON agent (tenant_id, name);
CREATE UNIQUE INDEX uq_agent_public_key ON agent (public_key);

INSERT INTO audit_action (code) VALUES
    ('build.runner.register');
