-- V82: download-only upgrade prechecks (M11-4, T266).
CREATE TABLE system_upgrade_check (
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    from_version VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    to_version VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    package_name VARCHAR(255) NOT NULL COLLATE utf8mb4_bin,
    package_sha256 VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    status VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    detail VARCHAR(2048) NOT NULL COLLATE utf8mb4_bin,
    created_by VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    created_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT ck_system_upgrade_status CHECK (status IN ('PASSED', 'FAILED', 'BLOCKED')),
    CONSTRAINT ck_system_upgrade_sha CHECK (LENGTH(package_sha256) = 64)
) ENGINE = InnoDB;
CREATE INDEX idx_system_upgrade_created ON system_upgrade_check (created_at_epoch_millis);

INSERT INTO audit_action (code) VALUES ('system.upgrade.precheck');
