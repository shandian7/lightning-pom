-- V3: human identities and what they may do in each tenant.
--
-- app_user has no tenant_id. This is the same carve-out already recorded for agent.public_key:
-- authentication happens before a tenant is chosen, so the lookup that proves who you are cannot be
-- filtered by a scope you have not yet selected. Tenant membership is its own table, which is also
-- what lets one person hold different roles in different tenants.

CREATE TABLE app_user (
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    login_name VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    display_name VARCHAR(128) NOT NULL,
    password_hash VARCHAR(255) NULL,
    identity_source VARCHAR(16) NOT NULL,
    status VARCHAR(16) NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT ck_app_user_source CHECK (identity_source IN ('LOCAL', 'OIDC')),
    CONSTRAINT ck_app_user_status CHECK (status IN ('ACTIVE', 'DISABLED'))
) ENGINE = InnoDB;

CREATE UNIQUE INDEX uq_app_user_login ON app_user (login_name);

CREATE TABLE app_membership (
    user_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    role VARCHAR(16) NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    -- role is part of the key: an operator who is promoted to OWNER keeps both rows, and the read
    -- that builds a Principal unions them.
    PRIMARY KEY (user_id, tenant_id, role),
    CONSTRAINT ck_membership_role CHECK (role IN ('OWNER', 'OPERATOR', 'OBSERVER'))
) ENGINE = InnoDB;

CREATE INDEX idx_membership_tenant ON app_membership (tenant_id, role);
