-- V108: bearer-token doors into build configurations (P2#17).
--
-- build_hook already lets a service that can sign a request start a build; a CI job that only sends an
-- Authorization header needs a token instead, and both credentials on one row would make "who signed this" a
-- guess. The row holds the SHA-256 of the token and an eight-character prefix, never the plaintext:
-- token_hash is unique across tenants because the public route has no session and therefore no tenant to
-- search within - the digest is the address, and the row it resolves to carries the tenant.
--
-- The target is fixed at creation (config_id); a caller cannot name a runner or a branch per request, so one
-- narrow automation door never becomes a general dispatch channel. min_interval_seconds is the row's own rate
-- limit, spent by one conditional update in the store. No audit_action row: the run's own build.run event
-- carries actor build-trigger:<id>, the same shape build-hook and build-cron already use.

CREATE TABLE build_trigger (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    config_id VARCHAR(36) NOT NULL,
    name VARCHAR(64) NOT NULL,
    token_hash VARCHAR(64) NOT NULL,
    token_prefix VARCHAR(16) NOT NULL,
    min_interval_seconds INTEGER NOT NULL DEFAULT 60,
    expires_at_epoch_millis BIGINT NOT NULL,
    revoked_at_epoch_millis BIGINT NULL,
    last_used_at_epoch_millis BIGINT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    created_by VARCHAR(64) NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_build_trigger_interval CHECK (min_interval_seconds BETWEEN 0 AND 86400),
    CONSTRAINT ck_build_trigger_hash CHECK (length(token_hash) = 64)
);

CREATE UNIQUE INDEX uq_build_trigger_token ON build_trigger (token_hash);
CREATE UNIQUE INDEX uq_build_trigger_name ON build_trigger (tenant_id, config_id, name);
CREATE INDEX idx_build_trigger_config ON build_trigger (tenant_id, config_id);
