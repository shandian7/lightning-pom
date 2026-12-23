ALTER TABLE command_batch ADD COLUMN cancel_requested BOOLEAN NOT NULL DEFAULT 0;
INSERT INTO audit_action (code) VALUES ('command.batch.cancel');
