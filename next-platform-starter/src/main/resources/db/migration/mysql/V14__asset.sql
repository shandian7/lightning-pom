-- V14: SSH assets.
--
-- The row is tenant-scoped and the credential is an envelope this application produced; there is no
-- plaintext column, and no second unique key on the connection tuple - the same host may legitimately
-- be recorded twice for different purposes, and the operator's name is the handle.

CREATE TABLE asset (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    name VARCHAR(128) NOT NULL COLLATE utf8mb4_bin,
    host VARCHAR(255) NOT NULL COLLATE utf8mb4_bin,
    port INTEGER NOT NULL,
    username VARCHAR(128) NOT NULL COLLATE utf8mb4_bin,
    auth_type VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    secret_ciphertext TEXT NOT NULL,
    key_version INTEGER NOT NULL,
    host_key_fingerprint VARCHAR(128) NULL COLLATE utf8mb4_bin,
    remark VARCHAR(512) NULL COLLATE utf8mb4_bin,
    created_at_epoch_millis BIGINT NOT NULL,
    created_by VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    updated_at_epoch_millis BIGINT NOT NULL,
    updated_by VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_asset_auth CHECK (auth_type IN ('PASSWORD', 'KEY')),
    CONSTRAINT ck_asset_port CHECK (port BETWEEN 1 AND 65535)
) ENGINE = InnoDB;

CREATE UNIQUE INDEX uq_asset_name ON asset (tenant_id, name);
