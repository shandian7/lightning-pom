-- V88: T275 -- the files a release changed, and the rollbacks that take them back (roadmap M12-4).
--
-- Two new tables, the triggers that hold the references SQLite cannot enforce by itself, the rollback
-- button with its grants, and the two new verbs. The MySQL half states the same tables, columns, keys and
-- indexes; this half explains the shape SQLite forces.
--
-- build_release_file is one row per file one release changed on one machine. It is written while the
-- release runs - before the release overwrites the file - and it carries the old content's digest and the
-- spool ground that content was kept on, so a later rollback can put it back without reading the machine
-- again. A CREATED row carries no digest and no ground: there was no old content, and the rollback knows to
-- delete rather than to restore.
--
-- The unique index over (tenant_id, batch_id, target_id, relative_path) is the rule "a release touches each
-- path once": a second row for the same path would be a second fact about the same file, not a correction
-- of the first.
--
-- build_release_rollback is one row per operator's attempt to take a release's files back. It is a row of
-- its own rather than a column on the release, because a release can be rolled back more than once over its
-- life - the first attempt may have failed on one machine - and because the release's own terminal
-- describes the forward action and must not be rewritten by a later one. running_batch_id holds the batch id
-- while the rollback runs and becomes NULL on the terminal write, so the unique index over
-- (tenant_id, running_batch_id) is the claim "one rollback at a time per release" - the same shape V58
-- gave build_release_batch's running_run_id.
--
-- The capture-time CHECK keeps a row honest: a created file names no old content, and a replaced file names
-- all of it. A row that claims one thing and holds another is a rollback that would delete a file whose old
-- bytes nobody kept.
--
-- One existing table is rebuilt: build_release_step, because V59's CHECK only names the forward step
-- kinds and SQLite cannot change a CHECK in place. The two new tables are children of build_release_batch
-- and build_release, and the triggers below are the part of the reference rule every connection gets.
-- V87's rebuild of those two parents is deliberately not repeated: a DROP TABLE invalidates every trigger
-- that names the dropped table - including the ones that live on OTHER tables - and only the step table
-- needs a new CHECK here.

-- ---- widen the step vocabulary: SQLite has no DROP CHECK, so the table is rebuilt ----
-- V59's CHECK refuses the two kinds a rollback writes: CAPTURE (the old content was taken before the
-- overwrite) and DELETE (a file the release created was removed again). SQLite can only change a CHECK by
-- rebuilding the table, so the four triggers that name it are dropped first and re-created after the
-- rename - the same shape V87 used for the release tables. Dropping the table also invalidates every
-- trigger whose program reads it, which is why the two triggers that live on build_release and
-- build_release_batch are in this list too.

DROP TRIGGER IF EXISTS trg_build_release_step_batch_insert;
DROP TRIGGER IF EXISTS trg_build_release_step_target_insert;
DROP TRIGGER IF EXISTS trg_build_release_batch_step_delete;
DROP TRIGGER IF EXISTS trg_build_release_step_target_delete;

CREATE TABLE build_release_step_v88 (
    seq INTEGER PRIMARY KEY AUTOINCREMENT,
    tenant_id VARCHAR(36) NOT NULL,
    batch_id VARCHAR(36) NOT NULL,
    target_id VARCHAR(36) NULL,
    step VARCHAR(16) NOT NULL,
    status VARCHAR(16) NOT NULL,
    detail VARCHAR(256) NULL,
    occurred_at_epoch_millis BIGINT NOT NULL,
    CONSTRAINT ck_build_release_step_kind
        CHECK (step IN ('PRE_SCRIPT', 'PULL', 'CAPTURE', 'PUSH', 'DELETE', 'POST_SCRIPT', 'FINISH')),
    CONSTRAINT ck_build_release_step_status
        CHECK (status IN ('SUCCEEDED', 'FAILED', 'SKIPPED')),
    CONSTRAINT fk_build_release_step_batch FOREIGN KEY (tenant_id, batch_id)
        REFERENCES build_release_batch (tenant_id, id),
    CONSTRAINT fk_build_release_step_target FOREIGN KEY (tenant_id, target_id)
        REFERENCES build_release (tenant_id, id)
);

INSERT INTO build_release_step_v88
    (seq, tenant_id, batch_id, target_id, step, status, detail, occurred_at_epoch_millis)
    SELECT seq, tenant_id, batch_id, target_id, step, status, detail, occurred_at_epoch_millis
    FROM build_release_step;
DROP TABLE build_release_step;
ALTER TABLE build_release_step_v88 RENAME TO build_release_step;

CREATE INDEX idx_build_release_step_batch ON build_release_step (tenant_id, batch_id, seq);

CREATE TRIGGER trg_build_release_step_batch_insert BEFORE INSERT ON build_release_step
WHEN NOT EXISTS (
    SELECT 1 FROM build_release_batch WHERE tenant_id = NEW.tenant_id AND id = NEW.batch_id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release_step.batch_id points at no batch row');
END;

CREATE TRIGGER trg_build_release_step_target_insert BEFORE INSERT ON build_release_step
WHEN NEW.target_id IS NOT NULL AND NOT EXISTS (
    SELECT 1 FROM build_release WHERE tenant_id = NEW.tenant_id AND id = NEW.target_id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release_step.target_id points at no target row');
END;

CREATE TRIGGER trg_build_release_batch_step_delete BEFORE DELETE ON build_release_batch
WHEN EXISTS (
    SELECT 1 FROM build_release_step WHERE tenant_id = OLD.tenant_id AND batch_id = OLD.id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release_step rows still name this batch');
END;

CREATE TRIGGER trg_build_release_step_target_delete BEFORE DELETE ON build_release
WHEN EXISTS (
    SELECT 1 FROM build_release_step WHERE tenant_id = OLD.tenant_id AND target_id = OLD.id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release_step rows still name this target');
END;

-- ============================ build_release_file ============================
CREATE TABLE build_release_file (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    batch_id VARCHAR(36) NOT NULL,
    target_id VARCHAR(36) NOT NULL,
    relative_path VARCHAR(512) NOT NULL,
    file_action VARCHAR(16) NOT NULL,
    old_sha256 VARCHAR(64) NULL,
    old_size_bytes BIGINT NOT NULL DEFAULT 0,
    backup_path VARCHAR(512) NULL,
    rollback_state VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    captured_at_epoch_millis BIGINT NOT NULL,
    rolled_back_at_epoch_millis BIGINT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_build_release_file_action CHECK (file_action IN ('CREATED', 'REPLACED')),
    CONSTRAINT ck_build_release_file_rollback_state
        CHECK (rollback_state IN ('PENDING', 'ROLLED_BACK', 'ROLLBACK_FAILED')),
    CONSTRAINT ck_build_release_file_content CHECK (
        (file_action = 'CREATED' AND old_sha256 IS NULL AND old_size_bytes = 0 AND backup_path IS NULL)
        OR
        (file_action = 'REPLACED' AND old_sha256 IS NOT NULL AND old_size_bytes > 0 AND backup_path IS NOT NULL)),
    CONSTRAINT fk_build_release_file_batch FOREIGN KEY (tenant_id, batch_id)
        REFERENCES build_release_batch (tenant_id, id),
    CONSTRAINT fk_build_release_file_target FOREIGN KEY (tenant_id, target_id)
        REFERENCES build_release (tenant_id, id)
);

CREATE UNIQUE INDEX uq_build_release_file_path
    ON build_release_file (tenant_id, batch_id, target_id, relative_path);
CREATE INDEX idx_build_release_file_batch ON build_release_file (tenant_id, batch_id);

-- ============================ build_release_rollback ============================
CREATE TABLE build_release_rollback (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    batch_id VARCHAR(36) NOT NULL,
    running_batch_id VARCHAR(36) NULL,
    status VARCHAR(16) NOT NULL,
    target_count INTEGER NOT NULL DEFAULT 0,
    succeeded_count INTEGER NOT NULL DEFAULT 0,
    failed_count INTEGER NOT NULL DEFAULT 0,
    requested_by VARCHAR(64) NOT NULL,
    requested_at_epoch_millis BIGINT NOT NULL,
    finished_at_epoch_millis BIGINT NULL,
    failure_reason VARCHAR(64) NULL,
    failure_detail VARCHAR(256) NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_build_release_rollback_status
        CHECK (status IN ('RUNNING', 'SUCCEEDED', 'PARTIAL', 'FAILED')),
    CONSTRAINT ck_build_release_rollback_counts
        CHECK (target_count >= 0 AND succeeded_count >= 0 AND failed_count >= 0),
    CONSTRAINT fk_build_release_rollback_batch FOREIGN KEY (tenant_id, batch_id)
        REFERENCES build_release_batch (tenant_id, id)
);

CREATE UNIQUE INDEX uq_build_release_rollback_running
    ON build_release_rollback (tenant_id, running_batch_id);
CREATE INDEX idx_build_release_rollback_batch
    ON build_release_rollback (tenant_id, batch_id, requested_at_epoch_millis);

-- ---- triggers on build_release_file: the references SQLite only holds for a pragma'd connection ----
CREATE TRIGGER trg_build_release_file_batch_insert BEFORE INSERT ON build_release_file
WHEN NOT EXISTS (
    SELECT 1 FROM build_release_batch WHERE tenant_id = NEW.tenant_id AND id = NEW.batch_id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release_file.batch_id points at no batch row');
END;

CREATE TRIGGER trg_build_release_file_target_insert BEFORE INSERT ON build_release_file
WHEN NOT EXISTS (
    SELECT 1 FROM build_release WHERE tenant_id = NEW.tenant_id AND id = NEW.target_id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release_file.target_id points at no target row');
END;

-- ---- triggers on build_release_rollback ----
CREATE TRIGGER trg_build_release_rollback_batch_insert BEFORE INSERT ON build_release_rollback
WHEN NOT EXISTS (
    SELECT 1 FROM build_release_batch WHERE tenant_id = NEW.tenant_id AND id = NEW.batch_id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release_rollback.batch_id points at no batch row');
END;

-- ---- triggers on the parents: a batch or a target with children may not be deleted ----
CREATE TRIGGER trg_build_release_file_batch_delete BEFORE DELETE ON build_release_batch
WHEN EXISTS (
    SELECT 1 FROM build_release_file WHERE tenant_id = OLD.tenant_id AND batch_id = OLD.id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release_file rows still name this batch');
END;

CREATE TRIGGER trg_build_release_rollback_batch_delete BEFORE DELETE ON build_release_batch
WHEN EXISTS (
    SELECT 1 FROM build_release_rollback WHERE tenant_id = OLD.tenant_id AND batch_id = OLD.id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release_rollback rows still name this batch');
END;

CREATE TRIGGER trg_build_release_file_target_delete BEFORE DELETE ON build_release
WHEN EXISTS (
    SELECT 1 FROM build_release_file WHERE tenant_id = OLD.tenant_id AND target_id = OLD.id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: build_release_file rows still name this target');
END;

-- ---- the rollback button and its grants (V77's shape) ----
-- A button is granted to the roles that hold its action. The rows are written for the tenants that
-- exist now, because the bootstrap is idempotent per role and would not add a menu to a role that
-- already exists. The built-in roles are named by their template, the same two ids RbacBootstrap
-- carries.
INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES
    ('builds.rollback', 'BUTTON', 'builds', NULL, 'menu.builds.rollback', 'MANAGE_RELEASE_ROLLBACK', 27);

INSERT INTO tenant_role_action (tenant_id, role_id, action)
SELECT tenant_id, id, 'MANAGE_RELEASE_ROLLBACK' FROM tenant_role
WHERE template_id = '00000000-0000-0000-0000-000000000001';

INSERT INTO tenant_role_action (tenant_id, role_id, action)
SELECT tenant_id, id, 'MANAGE_RELEASE_ROLLBACK' FROM tenant_role
WHERE template_id = '00000000-0000-0000-0000-000000000002';

INSERT INTO tenant_role_menu (tenant_id, role_id, menu_code)
SELECT tenant_id, id, 'builds.rollback' FROM tenant_role
WHERE template_id IN ('00000000-0000-0000-0000-000000000001', '00000000-0000-0000-0000-000000000002');

-- The platform templates gain the action too: the tenant roles above are the copies that exist now,
-- while a tenant created later is seeded from these templates. Leaving the template behind would give
-- every future tenant a role whose action set disagrees with the one this migration just granted.
INSERT INTO platform_role_template_action (template_id, action) VALUES
    ('00000000-0000-0000-0000-000000000001', 'MANAGE_RELEASE_ROLLBACK'),
    ('00000000-0000-0000-0000-000000000002', 'MANAGE_RELEASE_ROLLBACK');

-- audit verbs (exact V87 spelling). file.delete is deliberately not seeded here: V43 already holds it
-- in the reference table, and the primary key would refuse a second row for the same verb.
INSERT INTO audit_action (code) VALUES ('build.release.rollback');
INSERT INTO audit_action (code) VALUES ('file.capture');
