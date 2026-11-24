-- V54: the webhook door of one build configuration (T230, roadmap M7-7).
--
-- A separate table rather than columns on build_config: a trigger is its own decision with its own
-- lifecycle (set, rotate, clear), and the configuration row is written by operators who may never touch a
-- hook. The secret is the same envelope as every other credential this build writes - ciphertext plus a key
-- version, no plaintext column. Deleting the configuration takes its hook with it: a trigger for a
-- configuration that is gone has nothing to run.
--
-- The vocabulary grows by two because setting and clearing a hook are two events an operator causes; a
-- webhook firing is not an operator's action, so it is audited as build.run like any other start.

CREATE TABLE build_hook (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    config_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    secret_ciphertext TEXT NOT NULL,
    key_version INTEGER NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    updated_by VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    PRIMARY KEY (tenant_id, config_id),
    CONSTRAINT ck_build_hook_key_version CHECK (key_version >= 1),
    CONSTRAINT fk_build_hook_config FOREIGN KEY (tenant_id, config_id)
        REFERENCES build_config (tenant_id, id) ON DELETE CASCADE
) ENGINE = InnoDB;

INSERT INTO audit_action (code) VALUES
    ('build.hook.set'),
    ('build.hook.clear');
