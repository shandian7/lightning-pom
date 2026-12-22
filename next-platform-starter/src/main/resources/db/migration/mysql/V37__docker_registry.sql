-- V37: private registry credentials (T214).
--
-- One row per registry host per tenant. The credential is an envelope this application produced, exactly like
-- the asset table's: there is no plaintext column, and the unique key is the host because that is what a pull
-- names. The CHECK is one line on purpose: BoundedColumnInventoryTest reads constraints line by line.

CREATE TABLE docker_registry (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    host VARCHAR(255) NOT NULL COLLATE utf8mb4_bin,
    username VARCHAR(128) NOT NULL COLLATE utf8mb4_bin,
    secret_ciphertext TEXT NOT NULL,
    key_version INTEGER NOT NULL,
    created_by VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    created_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_docker_registry_key_version CHECK (key_version >= 1)
) ENGINE = InnoDB;

CREATE UNIQUE INDEX uq_docker_registry_host ON docker_registry (tenant_id, host);
