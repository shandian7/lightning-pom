-- V100: tenant-scoped environment variables (M15-5, T300).
--
-- One row per name. A value is either plaintext or sealed, never both: the CHECK is the schema's answer to a
-- row that could be read two ways, and the ciphertext column carries the keyring version that opens it so a
-- rotation can re-seal without knowing what the value was.
--
-- The key column is `var_key`, not `key`: MySQL reserves `key`. Names follow the script placeholder rule
-- (letters, digits, underscore), because these names are substituted into script bodies and build commands by
-- the same renderer, and a name that renderer cannot see would be a row that looks useful and is not.
--
-- updated_by/at are the write's own facts, not the creator's: a shared variable changes hands, and the read
-- shows who touched it last. No foreign key to any script or build: the set is tenant-wide by definition.

CREATE TABLE tenant_variable (
    tenant_id VARCHAR(36) NOT NULL,
    var_key VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    plain_value VARCHAR(4096) NULL,
    sealed_value TEXT NULL,
    key_version INTEGER NULL,
    is_secret BOOLEAN NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    created_by VARCHAR(64) NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    updated_by VARCHAR(64) NOT NULL,
    PRIMARY KEY (tenant_id, var_key),
    CONSTRAINT ck_tenant_variable_shape CHECK (
        (is_secret = FALSE AND plain_value IS NOT NULL AND sealed_value IS NULL AND key_version IS NULL)
        OR (is_secret = TRUE AND plain_value IS NULL AND sealed_value IS NOT NULL AND key_version IS NOT NULL)
    ),
    CONSTRAINT ck_tenant_variable_key_version CHECK (key_version IS NULL OR key_version >= 1)
);

INSERT INTO audit_action (code) VALUES ('identity.tenant.variable.set');
INSERT INTO audit_action (code) VALUES ('identity.tenant.variable.delete');
