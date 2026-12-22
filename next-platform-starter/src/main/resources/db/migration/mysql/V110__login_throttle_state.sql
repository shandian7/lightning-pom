-- V110: per-key serialization for atomic login-throttle admission. The failure events remain in login_failure;
-- this row is the short-lived lock/cleanup anchor that makes check-and-insert safe across cluster instances.

CREATE TABLE login_throttle_state (
    throttle_key VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    last_seen_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (throttle_key)
) ENGINE = InnoDB;

CREATE INDEX idx_login_throttle_state_seen ON login_throttle_state (last_seen_at_epoch_millis);
