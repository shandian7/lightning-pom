-- V144: whether the environment a caller asked for was dropped by entitlement.
--
-- The command channel drops the overlay rather than refusing the command when the caller lacks
-- COMMAND_ENVIRONMENT, and the run row has to say so: a caller that keeps asking for LD_PRELOAD and
-- keeps getting a clean run deserves to see that the variable never reached the machine.
--
-- Expand only: a new column with a default, no rewrite of existing rows.

ALTER TABLE command_run ADD COLUMN environment_dropped BOOLEAN NOT NULL DEFAULT FALSE;
