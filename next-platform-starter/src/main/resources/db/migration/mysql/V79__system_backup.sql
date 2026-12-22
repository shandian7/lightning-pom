-- V79: platform-level backup records (M11-1, T263).
CREATE TABLE system_backup (
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    format_version INT NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    size_bytes BIGINT NOT NULL,
    sha256 VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    storage_path VARCHAR(512) NOT NULL COLLATE utf8mb4_bin,
    status VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    created_by VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    note VARCHAR(256) NULL COLLATE utf8mb4_bin,
    PRIMARY KEY (id),
    CONSTRAINT ck_system_backup_status CHECK (status IN ('READY', 'RESTORE_STAGED', 'FAILED')),
    CONSTRAINT ck_system_backup_format CHECK (format_version >= 1),
    CONSTRAINT ck_system_backup_size CHECK (size_bytes >= 0),
    CONSTRAINT ck_system_backup_sha CHECK (LENGTH(sha256) = 64)
) ENGINE = InnoDB;
CREATE INDEX idx_system_backup_created ON system_backup (created_at_epoch_millis);

INSERT INTO audit_action (code) VALUES
    ('system.backup.create'),
    ('system.backup.delete'),
    ('system.backup.restore');
