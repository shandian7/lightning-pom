-- V15: one-time terminal tickets.
--
-- Only the digest of the token is stored; the token itself lives in the URL the browser opens once. A row
-- disappears on its first presentation, so "consumed" has no second state to get wrong. The expiry column
-- is indexed because every issue prunes what has aged out.

CREATE TABLE terminal_ticket (
    token_digest VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    user_id VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    asset_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    expires_at_epoch_millis BIGINT NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (token_digest)
) ENGINE = InnoDB;

CREATE INDEX ix_terminal_ticket_expiry ON terminal_ticket (expires_at_epoch_millis);
