-- V81: platform certificate inventory (M11-3, T265).
CREATE TABLE system_certificate (
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    name VARCHAR(128) NOT NULL COLLATE utf8mb4_bin,
    purpose VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    not_before_epoch_millis BIGINT NOT NULL,
    not_after_epoch_millis BIGINT NOT NULL,
    fingerprint VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    sealed_certificate TEXT NOT NULL,
    sealed_private_key TEXT NOT NULL,
    enabled BOOLEAN NOT NULL,
    created_by VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_by VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT ck_system_certificate_window CHECK (not_after_epoch_millis > not_before_epoch_millis),
    CONSTRAINT ck_system_certificate_fingerprint CHECK (LENGTH(fingerprint) = 64)
) ENGINE = InnoDB;
CREATE INDEX idx_system_certificate_not_after ON system_certificate (not_after_epoch_millis);

INSERT INTO audit_action (code) VALUES ('system.certificate.create'), ('system.certificate.delete');
