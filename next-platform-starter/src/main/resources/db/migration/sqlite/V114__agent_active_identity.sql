-- V114: revoked roster rows keep their history without reserving an active name or key.
--
-- Creating the active-only indexes first makes an existing active case-variant collision fail loudly. Only
-- after that proof are the old global indexes removed and active hex keys normalized; revoked identity bytes
-- remain untouched.

CREATE UNIQUE INDEX uq_agent_active_name ON agent (tenant_id, name)
    WHERE revoked_at_epoch_millis IS NULL;
CREATE UNIQUE INDEX uq_agent_active_public_key ON agent (LOWER(public_key))
    WHERE revoked_at_epoch_millis IS NULL;

DROP INDEX uq_agent_name;
DROP INDEX uq_agent_public_key;

UPDATE agent SET public_key = LOWER(public_key)
    WHERE revoked_at_epoch_millis IS NULL;
