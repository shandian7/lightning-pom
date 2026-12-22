-- V4: failed login counters. Pre-identity by design: the counter exists precisely for attempts that
-- never resolved to a user, so it is keyed by a digest of (source address, login name, tenant) and
-- carries no tenant_id column. Same carve-out already recorded for app_user and agent.public_key.
--
-- Rows are appended per failure and pruned on insert, so the table stays bounded by
-- MAX_FAILURES per key per window rather than growing with every guess.

CREATE TABLE login_failure (
    id BIGINT NOT NULL AUTO_INCREMENT,
    throttle_key VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    failed_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (id)
) ENGINE = InnoDB;

CREATE INDEX idx_login_failure_key ON login_failure (throttle_key, failed_at_epoch_millis);
