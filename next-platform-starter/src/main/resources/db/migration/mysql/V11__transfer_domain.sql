-- V11: the two enum columns that were left out of the rule the other three already follow.
--
-- Same decision as the SQLite file, same two constraints, and the shape differs only because this engine can
-- state them in place: no rebuild, no copy, no index to re-create. See the SQLite migration for why the domain
-- belongs to the engine at all - the row that cannot be read back answers 400 to whoever lists it, which is a
-- refusal aimed at the wrong party.
--
-- One engine-specific fact is worth writing down: MySQL parsed CHECK clauses without enforcing them before
-- 8.0.16, so "the migration ran" is not evidence here. The rejection is asserted by running it
-- (FileTransferDomainConstraintOnMysqlTest), which is also what pins this to a server that actually enforces.

ALTER TABLE file_transfer ADD CONSTRAINT ck_file_transfer_state
    CHECK (state IN ('IN_FLIGHT', 'COMPLETED', 'FAILED', 'CANCELLED'));

ALTER TABLE file_transfer ADD CONSTRAINT ck_file_transfer_direction
    CHECK (direction IN ('PUSH', 'PULL'));
