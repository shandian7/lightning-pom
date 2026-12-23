-- V91: SVN repository rows (M13b-1, T281). This half explains the rebuild SQLite forces.
--
-- SQLite cannot make an existing NOT NULL column nullable in place, so both tables are rebuilt under their
-- historical names. The repository's child is rebuilt too, not just renamed: a declared foreign key is part of
-- the schema text, and a connection with PRAGMA foreign_keys=ON must be able to migrate a V90 database that
-- already has a configuration pointing at a repository. The old child is dropped before the old parent, so the
-- key never sees a missing parent; the new child is created after the new parent, so every copied row resolves.
-- The V50 insert/update/delete triggers and both tables' indexes are recreated at the end.
--
-- The shape CHECK is the same sentence as MySQL's: one protocol, its own fields, never a half-git half-svn row.

-- Every trigger whose body names build_config must be recreated after the rename: SQLite rewrites trigger
-- bodies to the renamed table, and a stale trigger would point at a table that this migration drops.
DROP TRIGGER IF EXISTS trg_build_config_repository_insert;
DROP TRIGGER IF EXISTS trg_build_config_repository_update;
DROP TRIGGER IF EXISTS trg_git_repository_config_delete;
DROP TRIGGER IF EXISTS trg_build_run_config_insert;
DROP TRIGGER IF EXISTS trg_build_run_config_update;
DROP TRIGGER IF EXISTS trg_build_config_run_delete;
DROP TRIGGER IF EXISTS trg_build_hook_config_insert;
DROP TRIGGER IF EXISTS trg_build_hook_config_update;
DROP TRIGGER IF EXISTS trg_build_config_hook_delete;
DROP TRIGGER IF EXISTS trg_build_schedule_config_insert;
DROP TRIGGER IF EXISTS trg_build_config_schedule_delete;

ALTER TABLE build_config RENAME TO build_config_pre_v91;
ALTER TABLE git_repository RENAME TO git_repository_pre_v91;

CREATE TABLE git_repository (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    kind VARCHAR(8) NOT NULL DEFAULT 'GIT',
    url VARCHAR(512) NULL,
    username VARCHAR(128) NULL,
    secret_ciphertext TEXT NULL,
    key_version INTEGER NULL,
    svn_url VARCHAR(512) NULL,
    svn_username VARCHAR(128) NULL,
    svn_secret_ciphertext TEXT NULL,
    svn_key_version INTEGER NULL,
    svn_trust_anchor TEXT NULL,
    created_by VARCHAR(64) NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_git_repository_key_version CHECK (key_version IS NULL OR key_version >= 1),
    CONSTRAINT ck_git_repository_svn_key_version CHECK (svn_key_version IS NULL OR svn_key_version >= 1),
    CONSTRAINT ck_git_repository_kind CHECK (kind IN ('GIT', 'SVN')),
    CONSTRAINT ck_git_repository_shape CHECK (
        (kind = 'GIT' AND url IS NOT NULL AND username IS NOT NULL AND secret_ciphertext IS NOT NULL
            AND key_version IS NOT NULL AND svn_url IS NULL AND svn_username IS NULL
            AND svn_secret_ciphertext IS NULL AND svn_key_version IS NULL AND svn_trust_anchor IS NULL)
        OR
        (kind = 'SVN' AND svn_url IS NOT NULL AND svn_username IS NOT NULL
            AND svn_secret_ciphertext IS NOT NULL AND svn_key_version IS NOT NULL
            AND url IS NULL AND username IS NULL AND secret_ciphertext IS NULL AND key_version IS NULL)
    )
);

INSERT INTO git_repository (
    tenant_id, id, kind, url, username, secret_ciphertext, key_version,
    svn_url, svn_username, svn_secret_ciphertext, svn_key_version, svn_trust_anchor,
    created_by, created_at_epoch_millis)
SELECT tenant_id, id, 'GIT', url, username, secret_ciphertext, key_version,
       NULL, NULL, NULL, NULL, NULL, created_by, created_at_epoch_millis
FROM git_repository_pre_v91;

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
    build_type VARCHAR(16) NOT NULL DEFAULT 'SHELL' CHECK (build_type IN ('SHELL', 'DOCKER')),
    dockerfile VARCHAR(256) NULL,
    image_tag VARCHAR(255) NULL,
    schedule_cron VARCHAR(128) NULL,
    new_commit_only INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_build_config_retention CHECK (retention_days >= 1),
    CONSTRAINT fk_build_config_repository FOREIGN KEY (tenant_id, repository_id)
        REFERENCES git_repository (tenant_id, id)
);

INSERT INTO build_config (
    tenant_id, id, name, repository_id, branch, build_command, artifact_paths, retention_days,
    created_at_epoch_millis, created_by, updated_at_epoch_millis, updated_by,
    build_type, dockerfile, image_tag, schedule_cron, new_commit_only)
SELECT tenant_id, id, name, repository_id, branch, build_command, artifact_paths, retention_days,
       created_at_epoch_millis, created_by, updated_at_epoch_millis, updated_by,
       build_type, dockerfile, image_tag, schedule_cron, new_commit_only
FROM build_config_pre_v91;

DROP TABLE build_config_pre_v91;
DROP TABLE git_repository_pre_v91;

CREATE UNIQUE INDEX uq_git_repository_url ON git_repository (tenant_id, url);
CREATE UNIQUE INDEX uq_git_repository_svn_url ON git_repository (tenant_id, svn_url);

CREATE UNIQUE INDEX uq_build_config_name ON build_config (tenant_id, name);
CREATE INDEX idx_build_config_repository ON build_config (tenant_id, repository_id);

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

CREATE TRIGGER trg_build_run_config_insert BEFORE INSERT ON build_run
WHEN NOT EXISTS (
    SELECT 1 FROM build_config WHERE tenant_id = NEW.tenant_id AND id = NEW.config_id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_run.config_id points at no build_config row');
END;

CREATE TRIGGER trg_build_run_config_update BEFORE UPDATE OF config_id ON build_run
WHEN NOT EXISTS (
    SELECT 1 FROM build_config WHERE tenant_id = NEW.tenant_id AND id = NEW.config_id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_run.config_id points at no build_config row');
END;

CREATE TRIGGER trg_build_config_run_delete BEFORE DELETE ON build_config
WHEN EXISTS (
    SELECT 1 FROM build_run WHERE tenant_id = OLD.tenant_id AND config_id = OLD.id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_run rows still name this build_config');
END;

CREATE TRIGGER trg_build_hook_config_insert BEFORE INSERT ON build_hook
WHEN NOT EXISTS (
    SELECT 1 FROM build_config WHERE tenant_id = NEW.tenant_id AND id = NEW.config_id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_hook.config_id points at no build_config row');
END;

CREATE TRIGGER trg_build_hook_config_update BEFORE UPDATE OF config_id ON build_hook
WHEN NOT EXISTS (
    SELECT 1 FROM build_config WHERE tenant_id = NEW.tenant_id AND id = NEW.config_id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_hook.config_id points at no build_config row');
END;

CREATE TRIGGER trg_build_config_hook_delete AFTER DELETE ON build_config
FOR EACH ROW
BEGIN
    DELETE FROM build_hook WHERE tenant_id = OLD.tenant_id AND config_id = OLD.id;
END;

CREATE TRIGGER trg_build_schedule_config_insert BEFORE INSERT ON build_schedule
WHEN NOT EXISTS (
    SELECT 1 FROM build_config WHERE tenant_id = NEW.tenant_id AND id = NEW.config_id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_schedule.config_id points at no build_config row');
END;

CREATE TRIGGER trg_build_config_schedule_delete AFTER DELETE ON build_config
FOR EACH ROW
BEGIN
    DELETE FROM build_schedule WHERE tenant_id = OLD.tenant_id AND config_id = OLD.id;
END;

CREATE TRIGGER trg_git_repository_config_delete BEFORE DELETE ON git_repository
WHEN EXISTS (
    SELECT 1 FROM build_config WHERE tenant_id = OLD.tenant_id AND repository_id = OLD.id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: a build configuration still points at this repository');
END;
