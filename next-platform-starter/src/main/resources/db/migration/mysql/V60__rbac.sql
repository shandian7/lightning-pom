-- V60: the RBAC tables (docs/T245-rbac.md, D1 slice 1).
--
-- Roles, menus, row scopes and platform admins become rows rather than an enum plus a static map. The
-- change is additive on purpose: app_membership stays as rollback evidence until the final slice, and
-- no existing table loses a column. RoleBootstrap fills the tenant copies and member_role at startup
-- and at tenant creation, so the migration itself only creates the shape and the seed vocabulary.
--
-- Every string column states utf8mb4_bin explicitly. V51/V55/V57/V58 once inherited the schema default
-- utf8mb4_0900_ai_ci and Flyway stopped at V51 because the two ends of a foreign key disagreed; the
-- composite keys below all join on tenant_id / role_id / code, so the rule applies to all of them.
--
-- The six verbs join audit_action here rather than in a later migration: role writes are auditable from
-- the first slice, and AuditActionVocabularyInventoryTest reads these INSERTs in version order.

CREATE TABLE platform_role_template (
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    slug VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    name_key VARCHAR(128) NOT NULL COLLATE utf8mb4_bin,
    builtin BOOLEAN NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uq_platform_role_template_slug (slug)
);

CREATE TABLE platform_role_template_action (
    template_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    action VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    PRIMARY KEY (template_id, action),
    CONSTRAINT fk_platform_template_action FOREIGN KEY (template_id)
        REFERENCES platform_role_template (id) ON DELETE CASCADE
);

CREATE TABLE menu_item (
    code VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    kind VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    parent_code VARCHAR(64) NULL COLLATE utf8mb4_bin,
    route VARCHAR(128) NULL COLLATE utf8mb4_bin,
    title_key VARCHAR(128) NOT NULL COLLATE utf8mb4_bin,
    action_code VARCHAR(64) NULL COLLATE utf8mb4_bin,
    order_no INT NOT NULL,
    PRIMARY KEY (code),
    CONSTRAINT ck_menu_kind CHECK (kind IN ('PAGE', 'BUTTON'))
);

CREATE TABLE tenant_role (
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    template_id VARCHAR(36) NULL COLLATE utf8mb4_bin,
    slug VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    name_key VARCHAR(128) NOT NULL COLLATE utf8mb4_bin,
    builtin BOOLEAN NOT NULL,
    version BIGINT NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    created_by VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    PRIMARY KEY (id),
    UNIQUE KEY uq_tenant_role_slug (tenant_id, slug),
    UNIQUE KEY uq_tenant_role_tenant_id (tenant_id, id)
);

CREATE TABLE tenant_role_action (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    role_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    action VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    PRIMARY KEY (tenant_id, role_id, action),
    CONSTRAINT fk_tenant_role_action FOREIGN KEY (tenant_id, role_id)
        REFERENCES tenant_role (tenant_id, id) ON DELETE CASCADE
);

CREATE TABLE tenant_role_menu (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    role_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    menu_code VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    PRIMARY KEY (tenant_id, role_id, menu_code),
    CONSTRAINT fk_tenant_role_menu FOREIGN KEY (tenant_id, role_id)
        REFERENCES tenant_role (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_tenant_role_menu_item FOREIGN KEY (menu_code)
        REFERENCES menu_item (code) ON DELETE RESTRICT
);

CREATE TABLE tenant_role_scope (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    role_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    resource_type VARCHAR(32) NOT NULL COLLATE utf8mb4_bin,
    kind VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    PRIMARY KEY (tenant_id, role_id, resource_type),
    CONSTRAINT fk_tenant_role_scope FOREIGN KEY (tenant_id, role_id)
        REFERENCES tenant_role (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_role_scope_kind CHECK (kind IN ('TENANT', 'SELF', 'CUSTOM'))
);

CREATE TABLE tenant_role_scope_resource (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    role_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    resource_type VARCHAR(32) NOT NULL COLLATE utf8mb4_bin,
    resource_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    PRIMARY KEY (tenant_id, role_id, resource_type, resource_id),
    CONSTRAINT fk_tenant_role_scope_resource FOREIGN KEY (tenant_id, role_id, resource_type)
        REFERENCES tenant_role_scope (tenant_id, role_id, resource_type) ON DELETE CASCADE
);

CREATE TABLE member_role (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    user_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    role_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    created_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, user_id, role_id),
    CONSTRAINT fk_member_role FOREIGN KEY (tenant_id, role_id)
        REFERENCES tenant_role (tenant_id, id) ON DELETE CASCADE
);

CREATE TABLE platform_admin (
    user_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    created_at_epoch_millis BIGINT NOT NULL,
    created_by VARCHAR(36) NULL COLLATE utf8mb4_bin,
    PRIMARY KEY (user_id)
);

CREATE TABLE tenant_rbac_lock (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    version BIGINT NOT NULL,
    PRIMARY KEY (tenant_id)
);

CREATE INDEX idx_member_role_user ON member_role (tenant_id, user_id);
CREATE INDEX idx_member_role_role ON member_role (tenant_id, role_id);
CREATE INDEX idx_tenant_role_tenant ON tenant_role (tenant_id);
CREATE INDEX idx_tenant_role_scope_role ON tenant_role_scope (tenant_id, role_id);
CREATE INDEX idx_menu_item_order ON menu_item (order_no);

-- V60 seeds: the three platform templates and the menu catalog. The action sets are copied
-- verbatim from RoleBasedAuthorizer's static GRANTS so the first boot behaves exactly as the
-- old table did. Action.java carries 35 actions; the seed below copies exactly those, because a
-- missing action would turn a working route into a 403 on upgrade.

INSERT INTO platform_role_template (id, slug, name_key, builtin, created_at_epoch_millis) VALUES
    ('00000000-0000-0000-0000-000000000001', 'owner', 'role.owner', 1, 0),
    ('00000000-0000-0000-0000-000000000002', 'operator', 'role.operator', 1, 0),
    ('00000000-0000-0000-0000-000000000003', 'observer', 'role.observer', 1, 0);

INSERT INTO platform_role_template_action (template_id, action) VALUES
    ('00000000-0000-0000-0000-000000000001', 'CREATE_ENROLLMENT_CODE'),
    ('00000000-0000-0000-0000-000000000001', 'REVOKE_AGENT'),
    ('00000000-0000-0000-0000-000000000001', 'ABORT_COMMAND'),
    ('00000000-0000-0000-0000-000000000001', 'DISPATCH_COMMAND'),
    ('00000000-0000-0000-0000-000000000001', 'PUSH_FILE'),
    ('00000000-0000-0000-0000-000000000001', 'PULL_FILE'),
    ('00000000-0000-0000-0000-000000000001', 'CANCEL_TRANSFER'),
    ('00000000-0000-0000-0000-000000000001', 'READ_TRANSFERS'),
    ('00000000-0000-0000-0000-000000000001', 'READ_COMMANDS'),
    ('00000000-0000-0000-0000-000000000001', 'READ_AUDIT'),
    ('00000000-0000-0000-0000-000000000001', 'READ_AGENTS'),
    ('00000000-0000-0000-0000-000000000001', 'READ_DOCKER'),
    ('00000000-0000-0000-0000-000000000001', 'MANAGE_DOCKER'),
    ('00000000-0000-0000-0000-000000000001', 'MANAGE_DOCKER_REGISTRY'),
    ('00000000-0000-0000-0000-000000000001', 'READ_BUILDS'),
    ('00000000-0000-0000-0000-000000000001', 'MANAGE_BUILD_REPOSITORY'),
    ('00000000-0000-0000-0000-000000000001', 'MANAGE_BUILDS'),
    ('00000000-0000-0000-0000-000000000001', 'READ_ASSETS'),
    ('00000000-0000-0000-0000-000000000001', 'MANAGE_ASSETS'),
    ('00000000-0000-0000-0000-000000000001', 'READ_SCRIPTS'),
    ('00000000-0000-0000-0000-000000000001', 'MANAGE_SCRIPTS'),
    ('00000000-0000-0000-0000-000000000001', 'OPEN_TERMINAL'),
    ('00000000-0000-0000-0000-000000000001', 'MANAGE_MEMBERSHIP'),
    ('00000000-0000-0000-0000-000000000001', 'READ_MEMBERSHIP'),
    ('00000000-0000-0000-0000-000000000001', 'CREATE_TENANT'),
    ('00000000-0000-0000-0000-000000000001', 'PROVISION_USER'),
    ('00000000-0000-0000-0000-000000000001', 'RESET_MEMBER_PASSWORD'),
    ('00000000-0000-0000-0000-000000000001', 'MANAGE_USER_STATUS'),
    ('00000000-0000-0000-0000-000000000001', 'READ_SESSIONS'),
    ('00000000-0000-0000-0000-000000000001', 'EVICT_SESSION'),
    ('00000000-0000-0000-0000-000000000001', 'RESET_MEMBER_MFA'),
    ('00000000-0000-0000-0000-000000000001', 'MANAGE_IDENTITIES'),
    ('00000000-0000-0000-0000-000000000001', 'MANAGE_INVITATIONS'),
    ('00000000-0000-0000-0000-000000000001', 'READ_FILES'),
    ('00000000-0000-0000-0000-000000000001', 'MANAGE_FILES'),
    ('00000000-0000-0000-0000-000000000002', 'ABORT_COMMAND'),
    ('00000000-0000-0000-0000-000000000002', 'DISPATCH_COMMAND'),
    ('00000000-0000-0000-0000-000000000002', 'PUSH_FILE'),
    ('00000000-0000-0000-0000-000000000002', 'PULL_FILE'),
    ('00000000-0000-0000-0000-000000000002', 'CANCEL_TRANSFER'),
    ('00000000-0000-0000-0000-000000000002', 'READ_TRANSFERS'),
    ('00000000-0000-0000-0000-000000000002', 'READ_COMMANDS'),
    ('00000000-0000-0000-0000-000000000002', 'READ_AUDIT'),
    ('00000000-0000-0000-0000-000000000002', 'READ_AGENTS'),
    ('00000000-0000-0000-0000-000000000002', 'READ_DOCKER'),
    ('00000000-0000-0000-0000-000000000002', 'MANAGE_DOCKER'),
    ('00000000-0000-0000-0000-000000000002', 'READ_BUILDS'),
    ('00000000-0000-0000-0000-000000000002', 'MANAGE_BUILDS'),
    ('00000000-0000-0000-0000-000000000002', 'READ_ASSETS'),
    ('00000000-0000-0000-0000-000000000002', 'READ_SCRIPTS'),
    ('00000000-0000-0000-0000-000000000002', 'MANAGE_SCRIPTS'),
    ('00000000-0000-0000-0000-000000000002', 'OPEN_TERMINAL'),
    ('00000000-0000-0000-0000-000000000002', 'READ_FILES'),
    ('00000000-0000-0000-0000-000000000002', 'MANAGE_FILES'),
    ('00000000-0000-0000-0000-000000000003', 'READ_TRANSFERS'),
    ('00000000-0000-0000-0000-000000000003', 'READ_COMMANDS'),
    ('00000000-0000-0000-0000-000000000003', 'READ_AUDIT'),
    ('00000000-0000-0000-0000-000000000003', 'READ_AGENTS'),
    ('00000000-0000-0000-0000-000000000003', 'READ_ASSETS'),
    ('00000000-0000-0000-0000-000000000003', 'READ_SCRIPTS');

INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES
    ('agents', 'PAGE', NULL, '#/agents', 'menu.agents', NULL, 1),
    ('assets', 'PAGE', NULL, '#/assets', 'menu.assets', NULL, 2),
    ('scripts', 'PAGE', NULL, '#/scripts', 'menu.scripts', NULL, 3),
    ('builds', 'PAGE', NULL, '#/builds', 'menu.builds', NULL, 4),
    ('audit', 'PAGE', NULL, '#/audit', 'menu.audit', NULL, 5),
    ('enroll', 'PAGE', NULL, '#/enroll', 'menu.enroll', NULL, 6),
    ('transfers', 'PAGE', NULL, '#/transfers', 'menu.transfers', NULL, 7),
    ('org', 'PAGE', NULL, '#/org', 'menu.org', NULL, 8),
    ('me', 'PAGE', NULL, '#/me', 'menu.me', NULL, 9),
    ('agents.enroll', 'BUTTON', 'agents', NULL, 'menu.agents.enroll', 'CREATE_ENROLLMENT_CODE', 10),
    ('agents.revoke', 'BUTTON', 'agents', NULL, 'menu.agents.revoke', 'REVOKE_AGENT', 11),
    ('agents.dispatch', 'BUTTON', 'agents', NULL, 'menu.agents.dispatch', 'DISPATCH_COMMAND', 12),
    ('agents.abort', 'BUTTON', 'agents', NULL, 'menu.agents.abort', 'ABORT_COMMAND', 13),
    ('assets.create', 'BUTTON', 'assets', NULL, 'menu.assets.create', 'MANAGE_ASSETS', 14),
    ('assets.files', 'BUTTON', 'assets', NULL, 'menu.assets.files', 'READ_FILES', 15),
    ('assets.terminal', 'BUTTON', 'assets', NULL, 'menu.assets.terminal', 'OPEN_TERMINAL', 16),
    ('scripts.create', 'BUTTON', 'scripts', NULL, 'menu.scripts.create', 'MANAGE_SCRIPTS', 17),
    ('builds.create', 'BUTTON', 'builds', NULL, 'menu.builds.create', 'MANAGE_BUILDS', 18),
    ('builds.run', 'BUTTON', 'builds', NULL, 'menu.builds.run', 'MANAGE_BUILDS', 19),
    ('builds.cancel', 'BUTTON', 'builds', NULL, 'menu.builds.cancel', 'MANAGE_BUILDS', 20),
    ('transfers.cancel', 'BUTTON', 'transfers', NULL, 'menu.transfers.cancel', 'CANCEL_TRANSFER', 21),
    ('org.invite', 'BUTTON', 'org', NULL, 'menu.org.invite', 'MANAGE_INVITATIONS', 22),
    ('org.roles', 'BUTTON', 'org', NULL, 'menu.org.roles', 'MANAGE_MEMBERSHIP', 23);

-- The six RBAC audit verbs are seeded by V61 together with their writers: an audit_action row with no
-- class that can append it fails AuditActionVocabularyInventoryTest, so the seed moves with the code.
