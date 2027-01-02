-- V166: the IP geo dataset. One row (id 'default') holds the whole accepted CSV text, its revision and the
-- facts a status read needs; the read side keeps a parsed lookup table in memory keyed by the revision, so
-- an upload or a refresh replaces the row atomically and every instance picks it up on its next read.
CREATE TABLE ip_geo_dataset (
    id VARCHAR(32) NOT NULL,
    revision VARCHAR(64) NOT NULL,
    source VARCHAR(16) NOT NULL,
    file_name VARCHAR(255) NULL,
    row_count INTEGER NOT NULL,
    size_bytes INTEGER NOT NULL,
    content TEXT NOT NULL,
    updated_by VARCHAR(64) NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT ck_ip_geo_dataset_source CHECK (source IN ('MANUAL', 'REMOTE')),
    CONSTRAINT ck_ip_geo_dataset_rows CHECK (row_count > 0 AND size_bytes > 0)
);

INSERT INTO audit_action (code) VALUES ('system.ip_geo.import');
INSERT INTO audit_action (code) VALUES ('system.ip_geo.refresh');
