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
-- A repository id alone would let tenant A's configuration name tenant B's row.
--
-- SQLite has no ALTER TABLE ADD CONSTRAINT, so the table is rebuilt under the name it has always had, the
-- shape V11, V43 and V44 used: rename the old table out of the way, create the new one with the key,
-- install the triggers, copy the rows, drop the old table, re-create the indexes. A foreign key is only
-- enforced on a connection that set PRAGMA foreign_keys=ON, and that pragma is per connection, so the
-- triggers are the part of the rule every connection gets; the declared key is the relational statement of
-- the same rule and what a connection that enables the pragma checks. V44's rebuilds only needed the child
-- side because app_user rows are never deleted; this reference's parent can be, so the third trigger
-- answers the delete too - the engine refusing the removal is the same fact the use case words as the 409.
-- The triggers are created before the rows are copied, so a database that already carries a configuration
-- naming no repository fails this migration rather than keeping it - the operator finding V16, V43 and V44
-- chose. Both trigger sentences carry the words the adapter reads to translate the violation into the
-- exception the use case already throws.
--
-- Every named index dropped with the old table is re-created below: a rebuild that forgot one would leave
-- the configuration listing or the in-use check paying a scan, and no assertion in the application would
-- say so (V11 records that failure). The MySQL half states the same key with ADD CONSTRAINT.

ALTER TABLE build_config RENAME TO build_config_pre_v50;

CREATE TABLE build_config (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    name VARCHAR(64) NOT NULL,
    repository_id VARCHAR(36) NOT NULL,
    branch VARCHAR(128) NOT NULL,
    build_command TEXT NOT NULL,
    artifact_paths VARCHAR(1024) NOT NULL,
    retention_days INTEGER NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    created_by VARCHAR(64) NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    updated_by VARCHAR(64) NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_build_config_retention CHECK (retention_days >= 1),
    CONSTRAINT fk_build_config_repository FOREIGN KEY (tenant_id, repository_id)
        REFERENCES git_repository (tenant_id, id)
);

CREATE TRIGGER trg_build_config_repository_insert BEFORE INSERT ON build_config
WHEN NOT EXISTS (
    SELECT 1 FROM git_repository WHERE tenant_id = NEW.tenant_id AND id = NEW.repository_id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_config.repository_id points at no git_repository row');
END;

CREATE TRIGGER trg_build_config_repository_update BEFORE UPDATE OF repository_id ON build_config
WHEN NOT EXISTS (
    SELECT 1 FROM git_repository WHERE tenant_id = NEW.tenant_id AND id = NEW.repository_id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_config.repository_id points at no git_repository row');
END;

CREATE TRIGGER trg_git_repository_config_delete BEFORE DELETE ON git_repository
WHEN EXISTS (
    SELECT 1 FROM build_config WHERE tenant_id = OLD.tenant_id AND repository_id = OLD.id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: a build configuration still points at this repository');
END;

INSERT INTO build_config (tenant_id, id, name, repository_id, branch, build_command, artifact_paths,
                          retention_days, created_at_epoch_millis, created_by, updated_at_epoch_millis, updated_by)
SELECT tenant_id, id, name, repository_id, branch, build_command, artifact_paths,
       retention_days, created_at_epoch_millis, created_by, updated_at_epoch_millis, updated_by
FROM build_config_pre_v50;

DROP TABLE build_config_pre_v50;

CREATE UNIQUE INDEX uq_build_config_name ON build_config (tenant_id, name);
CREATE INDEX idx_build_config_repository ON build_config (tenant_id, repository_id);
