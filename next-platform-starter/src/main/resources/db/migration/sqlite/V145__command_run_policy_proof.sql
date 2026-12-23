-- V145: the execution proof the machine reported, kept on the run row.
--
-- See the MySQL copy for why this exists. Nullable columns, no rewrite of existing rows: a row written
-- before this migration answers null, which reads as "no proof reported" rather than as a clean run.

ALTER TABLE command_run ADD COLUMN policy_id VARCHAR(64) NULL;
ALTER TABLE command_run ADD COLUMN cwd_root_id VARCHAR(36) NULL;
ALTER TABLE command_run ADD COLUMN cwd_relative VARCHAR(1024) NULL;
ALTER TABLE command_run ADD COLUMN env_names TEXT NULL;
ALTER TABLE command_run ADD COLUMN env_sha256 VARCHAR(64) NULL;
ALTER TABLE command_run ADD COLUMN refusal_code VARCHAR(64) NULL;
ALTER TABLE command_run ADD COLUMN refusal_field VARCHAR(256) NULL;
