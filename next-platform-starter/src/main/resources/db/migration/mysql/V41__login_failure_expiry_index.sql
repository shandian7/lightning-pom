-- V41: the global half of the login throttle's prune had no index to walk.
--
-- JdbcLoginThrottle writes two deletes per failure: its own key's expired rows (the V4 index, whose leading
-- column is throttle_key, answers that lookup) and a fleet-wide sweep keyed only on failed_at_epoch_millis.
-- The second statement cannot use an index that starts with the digest, so on a table holding every guessed
-- name it scanned the whole table - the work grew with the attack it exists to bound, and it ran on the
-- unauthenticated path. A single-column index on the timestamp is the smallest object that authorises the
-- range sweep; it does not duplicate idx_login_failure_key, whose leading column is the key.
--
-- One plain index, declared the same way on both engines. There is no partial index to consider: MySQL has
-- none, and a dialect-specific declaration would put the two migration directories out of step over an
-- object the migration scan compares file by file.

CREATE INDEX idx_login_failure_at ON login_failure (failed_at_epoch_millis);
