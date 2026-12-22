-- V153: cross-tenant invite codes. The plaintext code is never stored: token_hash is the SHA-256 hex of
-- it, unique so a presented code resolves to at most one row and an accidental second issue of the same
-- 256-bit value is impossible in practice.

CREATE TABLE cross_tenant_invite (
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    token_hash VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    invite_type VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    issuer_tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    issuer_user_id VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    resource_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    offered_side VARCHAR(16) NULL COLLATE utf8mb4_bin,
    max_uses INTEGER NOT NULL DEFAULT 1,
    used_count INTEGER NOT NULL DEFAULT 0,
    expires_at_epoch_millis BIGINT NOT NULL,
    revoked_at_epoch_millis BIGINT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uq_cross_tenant_invite_token UNIQUE (token_hash),
    CONSTRAINT ck_cross_tenant_invite_type CHECK (invite_type IN ('GRANT','TEMPLATE_SHARE')),
    CONSTRAINT ck_cross_tenant_invite_side
        CHECK (offered_side IS NULL OR offered_side IN ('UPSTREAM','DOWNSTREAM')),
    CONSTRAINT ck_cross_tenant_invite_uses
        CHECK (max_uses >= 1 AND used_count >= 0 AND used_count <= max_uses)
) ENGINE = InnoDB;

CREATE INDEX idx_cross_tenant_invite_issuer ON cross_tenant_invite (issuer_tenant_id);
