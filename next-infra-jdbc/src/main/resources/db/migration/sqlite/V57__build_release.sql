-- V57: one row per release attempt (roadmap M7-8b, T234). The MySQL half states the same table, keys and
-- indexes; this half explains the shape SQLite forces.
--
-- SQLite enforces a declared key only on a connection that set PRAGMA foreign_keys=ON, and that pragma is
-- per connection, so the triggers below are the part every connection gets: a release must name a run
-- that exists, and a run with releases may not be deleted. The declared key is the relational statement of
-- the same rule. Both trigger sentences carry the words the adapter reads ("foreign key" and
-- "build_release") so a refusal can be translated into the exception the route already speaks.
--
-- running_run_id is the derived half of "one release at a time per run": it holds the run id while the
-- row is RUNNING and becomes NULL on the terminal write. SQLite treats NULLs as distinct in a unique
-- index exactly like MySQL, so the history does not collide. The column exists because INSERT ... SELECT
-- WHERE NOT EXISTS is a read and a write that two concurrent requests can both pass.
--
-- There is no key from pre/post_script_id to script: a release is evidence of what was asked, and deleting
-- a script later must not refuse or rewrite that history.

CREATE TABLE build_release (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    config_id VARCHAR(36) NOT NULL,
    run_id VARCHAR(36) NOT NULL,
    running_run_id VARCHAR(36) NULL,
    status VARCHAR(16) NOT NULL,
    target_agent_id VARCHAR(36) NOT NULL,
    root_id VARCHAR(64) NOT NULL,
    target_path VARCHAR(512) NOT NULL,
    replace_existing INTEGER NOT NULL DEFAULT 0,
    pre_script_id VARCHAR(36) NULL,
    post_script_id VARCHAR(36) NULL,
    requested_by VARCHAR(64) NOT NULL,
    requested_at_epoch_millis BIGINT NOT NULL,
    finished_at_epoch_millis BIGINT NULL,
    artifact_count INTEGER NOT NULL DEFAULT 0,
    artifact_bytes BIGINT NOT NULL DEFAULT 0,
    failure_reason VARCHAR(64) NULL,
    failure_detail VARCHAR(256) NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_build_release_status CHECK (status IN ('RUNNING', 'SUCCEEDED', 'FAILED')),
    CONSTRAINT ck_build_release_count CHECK (artifact_count >= 0),
    CONSTRAINT fk_build_release_run FOREIGN KEY (tenant_id, run_id)
        REFERENCES build_run (tenant_id, id)
);

CREATE TRIGGER trg_build_release_run_insert BEFORE INSERT ON build_release
WHEN NOT EXISTS (
    SELECT 1 FROM build_run WHERE tenant_id = NEW.tenant_id AND id = NEW.run_id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release.run_id points at no build_run row');
END;

CREATE TRIGGER trg_build_release_run_update BEFORE UPDATE OF run_id ON build_release
WHEN NOT EXISTS (
    SELECT 1 FROM build_run WHERE tenant_id = NEW.tenant_id AND id = NEW.run_id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release.run_id points at no build_run row');
END;

CREATE TRIGGER trg_build_run_release_delete BEFORE DELETE ON build_run
WHEN EXISTS (
    SELECT 1 FROM build_release WHERE tenant_id = OLD.tenant_id AND run_id = OLD.id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release rows still name this build_run');
END;

CREATE UNIQUE INDEX uq_build_release_running ON build_release (tenant_id, running_run_id);
CREATE INDEX idx_build_release_run ON build_release (tenant_id, run_id, requested_at_epoch_millis);

INSERT INTO audit_action (code) VALUES
    ('build.release.start'),
    ('build.release.finish');
