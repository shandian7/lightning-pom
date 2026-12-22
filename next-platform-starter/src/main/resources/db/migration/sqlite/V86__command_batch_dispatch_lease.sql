ALTER TABLE command_batch ADD COLUMN dispatch_owner VARCHAR(64) NULL;
ALTER TABLE command_batch ADD COLUMN dispatch_lease_until BIGINT NULL;
