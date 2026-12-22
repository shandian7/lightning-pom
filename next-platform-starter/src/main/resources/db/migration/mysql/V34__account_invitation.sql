-- V34: one-shot invitations that create an account when accepted (roadmap M5, design in docs/T209-m5-closeout.md).
--
-- A row is a pending invitation, not an account: the account is written on the accepting request, so an
-- invitation that expires or is revoked leaves nothing behind and does not hold a globally unique login name.
--
-- digest is the SHA-256 of the secret; the secret itself is never stored and appears in exactly one response.
-- login_name has no unique index on purpose: the same name may have had earlier invitations (revoked or
-- expired), and the uniqueness that matters is enforced by app_user when the account is finally created.
--
-- accepted_at and revoked_at are the two ways a row stops being usable; redeem() sets the first in a
-- conditional UPDATE so the expiry check and the claim are one statement.

CREATE TABLE account_invitation (
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    digest VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    login_name VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    display_name VARCHAR(128) NOT NULL,
    roles VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    created_by VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    created_at_epoch_millis BIGINT NOT NULL,
    expires_at_epoch_millis BIGINT NOT NULL,
    accepted_at_epoch_millis BIGINT NULL,
    revoked_at_epoch_millis BIGINT NULL,
    PRIMARY KEY (id)
) ENGINE = InnoDB;

CREATE UNIQUE INDEX uq_account_invitation_digest ON account_invitation (digest);
CREATE INDEX ix_account_invitation_tenant ON account_invitation (tenant_id, created_at_epoch_millis);
