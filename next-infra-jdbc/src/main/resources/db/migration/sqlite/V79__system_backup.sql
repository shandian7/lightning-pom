-- V79: platform-level backup records (M11-1, T263).
CREATE TABLE system_backup (
    id VARCHAR(36) NOT NULL,
    format_version INT NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    size_bytes BIGINT NOT NULL,
    sha256 VARCHAR(64) NOT NULL,
    storage_path VARCHAR(512) NOT NULL,
    status VARCHAR(16) NOT NULL,
    created_by VARCHAR(64) NOT NULL,
    note VARCHAR(256) NULL,
    PRIMARY KEY (id),
    CONSTRAINT ck_system_backup_status CHECK (status IN ('READY', 'RESTORE_STAGED', 'FAILED')),
    CONSTRAINT ck_system_backup_format CHECK (format_version >= 1),
    CONSTRAINT ck_system_backup_size CHECK (size_bytes >= 0),
    CONSTRAINT ck_system_backup_sha CHECK (LENGTH(sha256) = 64)
);
CREATE INDEX idx_system_backup_created ON system_backup (created_at_epoch_millis);

INSERT INTO audit_action (code) VALUES
    ('system.backup.create'),
    ('system.backup.delete'),
    ('system.backup.restore');
