-- V103: signed agent self-upgrade (M15-10). One row per attempt; the package is never stored here.
CREATE TABLE agent_upgrade (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    agent_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    package_name VARCHAR(255) NOT NULL COLLATE utf8mb4_bin,
    from_version VARCHAR(32) NOT NULL COLLATE utf8mb4_bin,
    to_version VARCHAR(32) NOT NULL COLLATE utf8mb4_bin,
    package_sha256 VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    status VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    detail VARCHAR(512) NOT NULL COLLATE utf8mb4_bin,
    lease_owner VARCHAR(64) NULL COLLATE utf8mb4_bin,
    lease_expires_at_epoch_millis BIGINT NULL,
    created_by VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_agent_upgrade_status CHECK (status IN ('PRECHECKED', 'STAGED', 'APPLYING', 'SUCCEEDED', 'FAILED', 'ROLLED_BACK'))
) ENGINE = InnoDB;

CREATE INDEX idx_agent_upgrade_agent_time
    ON agent_upgrade (tenant_id, agent_id, created_at_epoch_millis);

INSERT INTO audit_action (code) VALUES ('agent.upgrade.precheck');
INSERT INTO audit_action (code) VALUES ('agent.upgrade.start');
INSERT INTO audit_action (code) VALUES ('agent.upgrade.observe');

