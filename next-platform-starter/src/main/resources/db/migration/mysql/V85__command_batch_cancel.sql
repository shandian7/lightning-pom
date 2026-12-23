ALTER TABLE command_batch ADD COLUMN cancel_requested BOOLEAN NOT NULL DEFAULT FALSE;
INSERT INTO audit_action (code) VALUES ('command.batch.cancel');
