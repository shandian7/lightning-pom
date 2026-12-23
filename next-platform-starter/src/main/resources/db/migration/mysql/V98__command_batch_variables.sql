-- V98: batch-level variables and secret references (M15-3, T298).
--
-- The dispatcher runs after the request thread and, in a cluster, may run on another instance, so the values
-- have to survive the 202. Variables are plaintext by definition (M3 variables never had an envelope); secrets
-- are asset ids, not credentials, and are opened only while one target is expanded.
--
-- Both columns are nullable and unconstrained: an old row has no variables, and the shape is validated at the
-- edge where a caller can be answered with 400 rather than by a CHECK that only the engine can refuse.

ALTER TABLE command_batch ADD COLUMN variables_json TEXT NULL;
ALTER TABLE command_batch ADD COLUMN secret_refs_json TEXT NULL;
