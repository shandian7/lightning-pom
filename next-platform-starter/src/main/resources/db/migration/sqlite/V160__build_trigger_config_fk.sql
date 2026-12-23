-- V160: a build trigger names a live build configuration.
--
-- Creating a trigger already proves the configuration exists, but the table never said so: deleting a build
-- configuration left its bearer-token rows behind, and a later row written by a path that forgot the cleanup
-- would have kept a public door pointing at nothing. The key makes the reference a database fact and lets the
-- configuration delete cascade instead of depending on every caller remembering.
--
-- SQLite checks a declared key only on a connection that set PRAGMA foreign_keys=ON, and that pragma is per
-- connection, so the triggers below are the part every connection gets: an insert or re-point must name a live
-- configuration, and deleting the configuration clears its triggers the way the key would. Rows that already
-- named a missing configuration are dropped by the copy; such a row could never start a run, because the
-- trigger path re-reads the configuration before dispatching.

CREATE TABLE build_trigger_next (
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
    CONSTRAINT ck_build_trigger_hash CHECK (length(token_hash) = 64),
    CONSTRAINT fk_build_trigger_config FOREIGN KEY (tenant_id, config_id)
        REFERENCES build_config (tenant_id, id) ON DELETE CASCADE
);

INSERT INTO build_trigger_next (
    tenant_id, id, config_id, name, token_hash, token_prefix, min_interval_seconds,
    expires_at_epoch_millis, revoked_at_epoch_millis, last_used_at_epoch_millis,
    created_at_epoch_millis, created_by)
SELECT
    t.tenant_id, t.id, t.config_id, t.name, t.token_hash, t.token_prefix, t.min_interval_seconds,
    t.expires_at_epoch_millis, t.revoked_at_epoch_millis, t.last_used_at_epoch_millis,
    t.created_at_epoch_millis, t.created_by
FROM build_trigger t
WHERE EXISTS (
    SELECT 1 FROM build_config c WHERE c.tenant_id = t.tenant_id AND c.id = t.config_id);

DROP TABLE build_trigger;

ALTER TABLE build_trigger_next RENAME TO build_trigger;

CREATE UNIQUE INDEX uq_build_trigger_token ON build_trigger (token_hash);
CREATE UNIQUE INDEX uq_build_trigger_name ON build_trigger (tenant_id, config_id, name);
CREATE INDEX idx_build_trigger_config ON build_trigger (tenant_id, config_id);

CREATE TRIGGER trg_build_trigger_config_insert BEFORE INSERT ON build_trigger
WHEN NOT EXISTS (
    SELECT 1 FROM build_config WHERE build_config.tenant_id = NEW.tenant_id AND build_config.id = NEW.config_id)
BEGIN
    SELECT RAISE(ABORT, 'build_trigger names a build configuration that does not exist');
END;

CREATE TRIGGER trg_build_trigger_config_update BEFORE UPDATE OF tenant_id, config_id ON build_trigger
WHEN NOT EXISTS (
    SELECT 1 FROM build_config WHERE build_config.tenant_id = NEW.tenant_id AND build_config.id = NEW.config_id)
BEGIN
    SELECT RAISE(ABORT, 'build_trigger names a build configuration that does not exist');
END;

CREATE TRIGGER trg_build_config_build_trigger_delete AFTER DELETE ON build_config
BEGIN
    DELETE FROM build_trigger WHERE tenant_id = OLD.tenant_id AND config_id = OLD.id;
END;
