-- V166: MySQL twin of the IP geo dataset migration. The content column is MEDIUMTEXT because the accepted
-- dataset ceiling (16 MiB of characters) does not fit TEXT's 64 KiB.
CREATE TABLE ip_geo_dataset (
    id VARCHAR(32) NOT NULL COLLATE utf8mb4_bin,
    revision VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    source VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    file_name VARCHAR(255) NULL,
    row_count INTEGER NOT NULL,
    size_bytes INTEGER NOT NULL,
    content MEDIUMTEXT NOT NULL,
    updated_by VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT ck_ip_geo_dataset_source CHECK (source IN ('MANUAL', 'REMOTE')),
    CONSTRAINT ck_ip_geo_dataset_rows CHECK (row_count > 0 AND size_bytes > 0)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_bin;

INSERT INTO audit_action (code) VALUES ('system.ip_geo.import');
INSERT INTO audit_action (code) VALUES ('system.ip_geo.refresh');
