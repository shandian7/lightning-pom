-- V145: the execution proof the machine reported, kept on the run row.
--
-- The result frame already said which rulebook and which directory and environment a command ran under,
-- and it reached the audit chain and stopped there. A reader asking "why did this run succeed from /etc
-- with LD_PRELOAD still set" should not have to walk the audit trail to learn that the overlay was
-- dropped before the child started.
--
-- Expand only: nullable columns, no rewrite of existing rows. Rows written before this exist answer
-- null, which reads as "the machine did not report a proof", not as a clean run.

ALTER TABLE command_run ADD COLUMN policy_id VARCHAR(64) NULL;
ALTER TABLE command_run ADD COLUMN cwd_root_id VARCHAR(36) NULL;
ALTER TABLE command_run ADD COLUMN cwd_relative VARCHAR(1024) NULL;
ALTER TABLE command_run ADD COLUMN env_names TEXT NULL;
ALTER TABLE command_run ADD COLUMN env_sha256 VARCHAR(64) NULL;
ALTER TABLE command_run ADD COLUMN refusal_code VARCHAR(64) NULL;
ALTER TABLE command_run ADD COLUMN refusal_field VARCHAR(256) NULL;
