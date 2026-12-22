-- V18: the same decision as the SQLite file - a filed stop instruction keeps what became of it.
--
-- A row used to disappear both on delivery and on expiry, so "not pending" was the same answer for a stop
-- that landed and a stop that quietly expired. The state column separates them, and terminal rows are kept
-- for the same one-day window before the collector takes them.
--
-- MySQL can add a column and a constraint in place, so no rebuild here. The collation matches V12's: the
-- state is compared as a literal in the adapters' WHERE clauses, and a case-insensitive collation would let
-- 'pending' satisfy a test for 'PENDING'.
--
-- Existing rows are pending by definition - a delivered or expired row was deleted under the old rule - so
-- their state_at is backfilled to the filing time, which is what the collector compares. The default of 0
-- exists only to satisfy NOT NULL on the way in; leaving it in place would make every existing row look
-- older than any window.
--
-- A database holding a state outside the list fails this migration, on InnoDB as on SQLite: MySQL 8.0.16+
-- validates existing rows when a CHECK is added. That is the point rather than a regression.

ALTER TABLE command_abort ADD COLUMN state VARCHAR(16) NOT NULL DEFAULT 'PENDING' COLLATE utf8mb4_bin;

ALTER TABLE command_abort ADD COLUMN state_at_epoch_millis BIGINT NOT NULL DEFAULT 0;

UPDATE command_abort SET state_at_epoch_millis = requested_at_epoch_millis;

ALTER TABLE command_abort ADD CONSTRAINT ck_command_abort_state CHECK (state IN ('PENDING', 'DELIVERED', 'EXPIRED'));