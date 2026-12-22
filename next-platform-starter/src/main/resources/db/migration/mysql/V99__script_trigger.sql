-- V99: script triggers, the public door into one stored script (M15-4, T299).
--
-- The row holds the SHA-256 of the token and an eight-character prefix, never the plaintext: the value is
-- returned once at creation and a reader of this table learns that a door exists without learning the key to
-- it. token_hash is unique across tenants because the public route has no session and therefore no tenant to
-- search within - the digest is the address, and the row it resolves to carries the tenant.
--
-- name is unique per script, not per tenant: a trigger belongs to the script it fires, and the console lists
-- them under it. The interval is the row's own budget, so two triggers for one script can rate-limit
-- differently; the store's claim statement reads this column rather than an argument.
--
-- No foreign key, for the reason the other product tables carry none: the script is deleted by its own use
-- case, and a trigger pointing at a missing script fails closed at run time (the run's own lookup answers 404).

CREATE TABLE script_trigger (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    script_id VARCHAR(36) NOT NULL,
    name VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    token_hash VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    token_prefix VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    agent_id VARCHAR(36) NOT NULL,
    variables_json TEXT NULL,
    min_interval_seconds INTEGER NOT NULL DEFAULT 60,
    expires_at_epoch_millis BIGINT NULL,
    revoked_at_epoch_millis BIGINT NULL,
    last_used_at_epoch_millis BIGINT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    created_by VARCHAR(64) NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_script_trigger_interval CHECK (min_interval_seconds BETWEEN 0 AND 86400),
    CONSTRAINT ck_script_trigger_hash CHECK (length(token_hash) = 64)
);

CREATE UNIQUE INDEX uq_script_trigger_token ON script_trigger (token_hash);
CREATE UNIQUE INDEX uq_script_trigger_name ON script_trigger (tenant_id, script_id, name);
CREATE INDEX idx_script_trigger_script ON script_trigger (tenant_id, script_id);

INSERT INTO audit_action (code) VALUES ('script.trigger');
