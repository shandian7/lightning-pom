-- T245: a member whose roles were deliberately cleared is not the same as a member never backfilled.
-- The marker is per tenant+user; its presence makes an empty member_role set a deny, while a legacy
-- membership with no marker keeps the upgrade fallback until it is synced.
CREATE TABLE tenant_member_rbac (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    user_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    marked_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, user_id)
) ENGINE = InnoDB;
