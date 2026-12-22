-- V50: the repository reference is held by the engine (review P1-2, 2026-11-14).
--
-- V49 wrote "no foreign key on purpose: the delete side answers the reference, see
-- DeleteGitRepositoryUseCase". That answer is a check-then-act split across two transactions: the delete
-- side reads build_config, sees nothing pointing at the row, deletes it - while a concurrent create
-- configuration passes its own repository-exists check in the window between the read and the delete. Both
-- transactions commit and build_config.repository_id names a row that is gone; the read a configuration's
-- run depends on has silently lost its credential row. An application-level check cannot hold under
-- concurrency because it reads state it does not own; the engine is the only layer that answers the
-- reference atomically, so the rule moves there and the use-case check stays as the friendly wording of
-- the same refusal (the store translates the violated key into the exception the use case already throws,
-- so the operator's answer is the 409 either way).
--
-- The key names the whole scope on purpose: (tenant_id, repository_id) -> git_repository (tenant_id, id).
-- A repository id alone would let tenant A's configuration name tenant B's row. The composite key needs an
-- index on the child columns, and V49's idx_build_config_repository already leads with (tenant_id,
-- repository_id), so this migration creates no index of its own and ConstraintIndexInventoryTest keeps
-- reading the same object set. Both sides are VARCHAR(36) utf8mb4_bin, which the key requires to be
-- identical.
--
-- RESTRICT is the shape on purpose: the reference is a credential a run depends on, so the answer to
-- "delete it anyway" is the conflict the use case already speaks, not a cascade that deletes someone's
-- build configuration for them. Adding the key validates the rows already in the database - a deployment
-- that carries a dangling reference fails here instead of keeping it, the same operator finding V16, V43
-- and V44 chose, and the repair is the question db/checks/tenant-invariants.sql would have asked.

ALTER TABLE build_config
    ADD CONSTRAINT fk_build_config_repository FOREIGN KEY (tenant_id, repository_id)
    REFERENCES git_repository (tenant_id, id) ON DELETE RESTRICT;
