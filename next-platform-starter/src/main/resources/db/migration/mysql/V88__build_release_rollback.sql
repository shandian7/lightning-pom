-- V88: T275 -- the files a release changed, and the rollbacks that take them back (roadmap M12-4).
--
-- Two new tables, the keys that hold the references, the rollback button with its grants, and the two
-- new verbs. The SQLite half explains the shape SQLite forces; this half states the same tables, columns,
-- keys and indexes.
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
-- The keys are RESTRICT rather than CASCADE: a captured file is the only record of what a release changed
-- on a machine, and a release is evidence. The columns carry the utf8mb4_bin collation their parents carry,
-- because MySQL refuses a foreign key between columns whose collations differ.

-- ---- widen the step vocabulary first (V59's CHECK refuses CAPTURE and DELETE) ----
-- The rollback writes two new step kinds into the log the release already has: CAPTURE (the old content
-- was taken before the overwrite) and DELETE (a file the release created was removed again). MySQL can
-- drop and re-add the CHECK in place; the SQLite half rebuilds the table, because SQLite has no DROP
-- CHECK.
ALTER TABLE build_release_step DROP CHECK ck_build_release_step_kind;
ALTER TABLE build_release_step ADD CONSTRAINT ck_build_release_step_kind
    CHECK (step IN ('PRE_SCRIPT', 'PULL', 'CAPTURE', 'PUSH', 'DELETE', 'POST_SCRIPT', 'FINISH'));

-- ============================ build_release_file ============================
CREATE TABLE build_release_file (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    batch_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    target_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    relative_path VARCHAR(512) NOT NULL COLLATE utf8mb4_bin,
    file_action VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    old_sha256 VARCHAR(64) NULL COLLATE utf8mb4_bin,
    old_size_bytes BIGINT NOT NULL DEFAULT 0,
    backup_path VARCHAR(512) NULL COLLATE utf8mb4_bin,
    rollback_state VARCHAR(16) NOT NULL DEFAULT 'PENDING' COLLATE utf8mb4_bin,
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
        REFERENCES build_release_batch (tenant_id, id) ON DELETE RESTRICT,
    CONSTRAINT fk_build_release_file_target FOREIGN KEY (tenant_id, target_id)
        REFERENCES build_release (tenant_id, id) ON DELETE RESTRICT
);

CREATE UNIQUE INDEX uq_build_release_file_path
    ON build_release_file (tenant_id, batch_id, target_id, relative_path);
CREATE INDEX idx_build_release_file_batch ON build_release_file (tenant_id, batch_id);

-- ============================ build_release_rollback ============================
CREATE TABLE build_release_rollback (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    batch_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    running_batch_id VARCHAR(36) NULL COLLATE utf8mb4_bin,
    status VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    target_count INTEGER NOT NULL DEFAULT 0,
    succeeded_count INTEGER NOT NULL DEFAULT 0,
    failed_count INTEGER NOT NULL DEFAULT 0,
    requested_by VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    requested_at_epoch_millis BIGINT NOT NULL,
    finished_at_epoch_millis BIGINT NULL,
    failure_reason VARCHAR(64) NULL COLLATE utf8mb4_bin,
    failure_detail VARCHAR(256) NULL COLLATE utf8mb4_bin,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_build_release_rollback_status
        CHECK (status IN ('RUNNING', 'SUCCEEDED', 'PARTIAL', 'FAILED')),
    CONSTRAINT ck_build_release_rollback_counts
        CHECK (target_count >= 0 AND succeeded_count >= 0 AND failed_count >= 0),
    CONSTRAINT fk_build_release_rollback_batch FOREIGN KEY (tenant_id, batch_id)
        REFERENCES build_release_batch (tenant_id, id) ON DELETE RESTRICT
);

CREATE UNIQUE INDEX uq_build_release_rollback_running
    ON build_release_rollback (tenant_id, running_batch_id);
CREATE INDEX idx_build_release_rollback_batch
    ON build_release_rollback (tenant_id, batch_id, requested_at_epoch_millis);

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
