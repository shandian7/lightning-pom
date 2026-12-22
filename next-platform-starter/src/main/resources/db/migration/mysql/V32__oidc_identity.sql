-- V32: the external identities bound to local accounts (roadmap M5, design in docs/T208-oidc.md).
--
-- A row is written only on the first successful OIDC sign-in, and it is what later sign-ins resolve by. The key
-- is (issuer, subject): both values come from the issuer and neither is reassigned by this platform. Email and
-- the login name are matching hints on that first sign-in, never the identity afterwards - an address that changes
-- hands cannot move a person to another account.
--
-- Global like app_user: authentication resolves a person before a tenant is chosen. The second unique index says
-- one account has at most one subject per issuer, so "rebind" is a schema refusal rather than a code path.

CREATE TABLE app_user_oidc (
    user_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    issuer VARCHAR(255) NOT NULL COLLATE utf8mb4_bin,
    subject VARCHAR(255) NOT NULL COLLATE utf8mb4_bin,
    email VARCHAR(320) NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    last_login_at_epoch_millis BIGINT NULL,
    PRIMARY KEY (issuer, subject)
) ENGINE = InnoDB;

CREATE UNIQUE INDEX uq_app_user_oidc_user ON app_user_oidc (user_id, issuer);
