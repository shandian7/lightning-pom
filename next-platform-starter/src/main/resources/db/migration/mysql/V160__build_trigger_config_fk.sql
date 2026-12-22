-- V160: a build trigger names a live build configuration.
--
-- Creating a trigger already proves the configuration exists, but the table never said so: deleting a build
-- configuration left its bearer-token rows behind, and a later row written by a path that forgot the cleanup
-- would have kept a public door pointing at nothing. The key makes the reference a database fact and lets the
-- configuration delete cascade instead of depending on every caller remembering.
--
-- Rows seeded before this migration may already name a deleted configuration; they are removed first so the
-- key can be added. Such a row can never start a run, because the trigger path re-reads the configuration
-- before dispatching. The identifier columns are normalized to utf8mb4_bin first: the parent carries that
-- collation, and MySQL refuses a foreign key between columns whose collations differ.

DELETE FROM build_trigger
WHERE NOT EXISTS (
    SELECT 1 FROM build_config
    WHERE build_config.tenant_id = build_trigger.tenant_id AND build_config.id = build_trigger.config_id);

ALTER TABLE build_trigger
    MODIFY tenant_id VARCHAR(36) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
    MODIFY config_id VARCHAR(36) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL;

ALTER TABLE build_trigger
    ADD CONSTRAINT fk_build_trigger_config FOREIGN KEY (tenant_id, config_id)
        REFERENCES build_config (tenant_id, id) ON DELETE CASCADE;
