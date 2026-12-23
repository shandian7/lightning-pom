-- V103: signed agent self-upgrade (M15-10). One row per attempt; the package is never stored here.
CREATE TABLE agent_upgrade (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    agent_id VARCHAR(36) NOT NULL,
    package_name VARCHAR(255) NOT NULL,
    from_version VARCHAR(32) NOT NULL,
    to_version VARCHAR(32) NOT NULL,
    package_sha256 VARCHAR(64) NOT NULL,
    status VARCHAR(16) NOT NULL,
    detail VARCHAR(512) NOT NULL,
    lease_owner VARCHAR(64) NULL,
    lease_expires_at_epoch_millis BIGINT NULL,
    created_by VARCHAR(64) NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_agent_upgrade_status CHECK (status IN ('PRECHECKED', 'STAGED', 'APPLYING', 'SUCCEEDED', 'FAILED', 'ROLLED_BACK'))
);

CREATE INDEX idx_agent_upgrade_agent_time ON agent_upgrade (tenant_id, agent_id, created_at_epoch_millis);

INSERT INTO audit_action (code) VALUES ('agent.upgrade.precheck');
INSERT INTO audit_action (code) VALUES ('agent.upgrade.start');
INSERT INTO audit_action (code) VALUES ('agent.upgrade.observe');

