-- V16: PostgreSQL twin of the IP geo dataset migration. TEXT holds the accepted 16 MiB character ceiling
-- without a length declaration.
CREATE TABLE ip_geo_dataset (
    id varchar(32) NOT NULL,
    revision varchar(64) NOT NULL,
    source varchar(16) NOT NULL,
    file_name varchar(255) NULL,
    row_count integer NOT NULL,
    size_bytes integer NOT NULL,
    content text NOT NULL,
    updated_by varchar(64) NOT NULL,
    updated_at_epoch_millis bigint NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT ck_ip_geo_dataset_source CHECK (source IN ('MANUAL', 'REMOTE')),
    CONSTRAINT ck_ip_geo_dataset_rows CHECK (row_count > 0 AND size_bytes > 0)
);

INSERT INTO audit_action (code) VALUES ('system.ip_geo.import');
INSERT INTO audit_action (code) VALUES ('system.ip_geo.refresh');
