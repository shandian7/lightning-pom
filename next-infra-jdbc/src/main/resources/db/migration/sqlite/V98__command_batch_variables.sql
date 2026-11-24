-- V98: batch-level variables and secret references (M15-3, T298). SQLite adds nullable columns in place;
-- the values are validated at the edge, so no CHECK is needed on either dialect.
ALTER TABLE command_batch ADD COLUMN variables_json TEXT NULL;
ALTER TABLE command_batch ADD COLUMN secret_refs_json TEXT NULL;
