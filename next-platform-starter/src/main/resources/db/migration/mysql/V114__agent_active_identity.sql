-- V114: revoked roster rows keep their history without reserving an active name or key.
--
-- The generated columns are NULL for revoked rows, so MySQL's unique-index treatment of NULL gives the
-- same active-only rule as SQLite's partial indexes. The new indexes are created before the old ones are
-- dropped: an existing active case-variant collision fails the migration instead of silently merging identities.
-- Only active keys are normalized; revoked rows keep their historical identity bytes.

ALTER TABLE agent
    ADD COLUMN active_public_key VARCHAR(256) COLLATE utf8mb4_bin
        GENERATED ALWAYS AS (CASE WHEN revoked_at_epoch_millis IS NULL THEN LOWER(public_key) ELSE NULL END) STORED,
    ADD COLUMN active_name VARCHAR(64) COLLATE utf8mb4_bin
        GENERATED ALWAYS AS (CASE WHEN revoked_at_epoch_millis IS NULL THEN name ELSE NULL END) STORED;

CREATE UNIQUE INDEX uq_agent_active_public_key ON agent (active_public_key);
CREATE UNIQUE INDEX uq_agent_active_name ON agent (tenant_id, active_name);

DROP INDEX uq_agent_public_key ON agent;
DROP INDEX uq_agent_name ON agent;

UPDATE agent SET public_key = LOWER(public_key)
    WHERE revoked_at_epoch_millis IS NULL;
