-- V48: the agent table learns a subject kind (T222, roadmap M7-2).
--
-- A build runner is the same kind of thing as an agent for identity's sake: it enrolls with a code, its key
-- signs the session handshake, and its roster row is what the audit chain points at. It is a different kind of
-- thing for every frame after the handshake - a runner takes build sessions, not command dispatch - so the
-- table carries which one a row is, with a default that keeps every existing row an agent.

ALTER TABLE agent ADD COLUMN kind VARCHAR(16) NOT NULL DEFAULT 'AGENT' COLLATE utf8mb4_bin;

ALTER TABLE agent ADD CONSTRAINT ck_agent_kind CHECK (kind IN ('AGENT', 'RUNNER'));

INSERT INTO audit_action (code) VALUES
    ('build.runner.register');
