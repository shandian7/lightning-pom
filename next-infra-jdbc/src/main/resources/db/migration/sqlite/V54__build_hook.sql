-- V54: the webhook door of one build configuration (T230, roadmap M7-7).
--
-- A separate table rather than columns on build_config: a trigger is its own decision with its own
-- lifecycle (set, rotate, clear), and the configuration row is written by operators who may never touch a
-- hook. The secret is the same envelope as every other credential this build writes - ciphertext plus a key
-- version, no plaintext column. Deleting the configuration takes its hook with it: a trigger for a
-- configuration that is gone has nothing to run.
--
-- SQLite enforces a declared key only on a connection that set PRAGMA foreign_keys=ON, and that pragma is
-- per connection, so the triggers below are the part every connection gets: a hook must name a configuration
-- that exists, and a configuration's removal takes its hook with it. BOTH directions of the declared key,
-- in other words, including the cascade V45 wrote for the session attributes for the same reason. The
-- declared key stays as the relational statement of the rule and what a connection with the pragma checks.
--
-- The vocabulary grows by two because setting and clearing a hook are two events an operator causes; a
-- webhook firing is not an operator's action, so it is audited as build.run like any other start.

CREATE TABLE build_hook (
    tenant_id VARCHAR(36) NOT NULL,
    config_id VARCHAR(36) NOT NULL,
    secret_ciphertext TEXT NOT NULL,
    key_version INTEGER NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    updated_by VARCHAR(64) NOT NULL,
    PRIMARY KEY (tenant_id, config_id),
    CONSTRAINT ck_build_hook_key_version CHECK (key_version >= 1),
    CONSTRAINT fk_build_hook_config FOREIGN KEY (tenant_id, config_id)
        REFERENCES build_config (tenant_id, id)
);

CREATE TRIGGER trg_build_hook_config_insert BEFORE INSERT ON build_hook
WHEN NOT EXISTS (
    SELECT 1 FROM build_config WHERE tenant_id = NEW.tenant_id AND id = NEW.config_id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_hook.config_id points at no build_config row');
END;

CREATE TRIGGER trg_build_hook_config_update BEFORE UPDATE OF config_id ON build_hook
WHEN NOT EXISTS (
    SELECT 1 FROM build_config WHERE tenant_id = NEW.tenant_id AND id = NEW.config_id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_hook.config_id points at no build_config row');
END;

CREATE TRIGGER trg_build_config_hook_delete AFTER DELETE ON build_config
FOR EACH ROW
BEGIN
    DELETE FROM build_hook WHERE tenant_id = OLD.tenant_id AND config_id = OLD.id;
END;

INSERT INTO audit_action (code) VALUES
    ('build.hook.set'),
    ('build.hook.clear');
