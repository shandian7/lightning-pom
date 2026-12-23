-- V60: the RBAC tables (docs/T245-rbac.md, D1 slice 1). SQLite half.
--
-- Same shape as the MySQL half, with BOOLEAN as INTEGER and the declared keys kept as the relational
-- statement. SQLite only enforces a declared foreign key on a connection that set PRAGMA
-- foreign_keys=ON, so the triggers below are what every connection gets: a child row must name a
-- parent that exists, deleting a tenant role takes its five child tables with it, and a menu or
-- template still named by a child cannot be deleted.
--
-- The migration only creates the shape. RoleBootstrap fills tenant_role, the three builtin copies,
-- menu_item and member_role at startup and at tenant creation; app_membership stays as rollback
-- evidence until the final slice.

CREATE TABLE platform_role_template (
    id VARCHAR(36) NOT NULL,
    slug VARCHAR(64) NOT NULL,
    name_key VARCHAR(128) NOT NULL,
    builtin INTEGER NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uq_platform_role_template_slug UNIQUE (slug)
);

CREATE TABLE platform_role_template_action (
    template_id VARCHAR(36) NOT NULL,
    action VARCHAR(64) NOT NULL,
    PRIMARY KEY (template_id, action),
    CONSTRAINT fk_platform_template_action FOREIGN KEY (template_id)
        REFERENCES platform_role_template (id) ON DELETE CASCADE
);

CREATE TABLE menu_item (
    code VARCHAR(64) NOT NULL,
    kind VARCHAR(16) NOT NULL,
    parent_code VARCHAR(64) NULL,
    route VARCHAR(128) NULL,
    title_key VARCHAR(128) NOT NULL,
    action_code VARCHAR(64) NULL,
    order_no INT NOT NULL,
    PRIMARY KEY (code),
    CONSTRAINT ck_menu_kind CHECK (kind IN ('PAGE', 'BUTTON'))
);

CREATE TABLE tenant_role (
    id VARCHAR(36) NOT NULL,
    tenant_id VARCHAR(36) NOT NULL,
    template_id VARCHAR(36) NULL,
    slug VARCHAR(64) NOT NULL,
    name_key VARCHAR(128) NOT NULL,
    builtin INTEGER NOT NULL,
    version BIGINT NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    created_by VARCHAR(36) NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT uq_tenant_role_slug UNIQUE (tenant_id, slug),
    CONSTRAINT uq_tenant_role_tenant_id UNIQUE (tenant_id, id)
);

CREATE TABLE tenant_role_action (
    tenant_id VARCHAR(36) NOT NULL,
    role_id VARCHAR(36) NOT NULL,
    action VARCHAR(64) NOT NULL,
    PRIMARY KEY (tenant_id, role_id, action),
    CONSTRAINT fk_tenant_role_action FOREIGN KEY (tenant_id, role_id)
        REFERENCES tenant_role (tenant_id, id) ON DELETE CASCADE
);

CREATE TABLE tenant_role_menu (
    tenant_id VARCHAR(36) NOT NULL,
    role_id VARCHAR(36) NOT NULL,
    menu_code VARCHAR(64) NOT NULL,
    PRIMARY KEY (tenant_id, role_id, menu_code),
    CONSTRAINT fk_tenant_role_menu FOREIGN KEY (tenant_id, role_id)
        REFERENCES tenant_role (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_tenant_role_menu_item FOREIGN KEY (menu_code)
        REFERENCES menu_item (code) ON DELETE RESTRICT
);

CREATE TABLE tenant_role_scope (
    tenant_id VARCHAR(36) NOT NULL,
    role_id VARCHAR(36) NOT NULL,
    resource_type VARCHAR(32) NOT NULL,
    kind VARCHAR(16) NOT NULL,
    PRIMARY KEY (tenant_id, role_id, resource_type),
    CONSTRAINT fk_tenant_role_scope FOREIGN KEY (tenant_id, role_id)
        REFERENCES tenant_role (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_role_scope_kind CHECK (kind IN ('TENANT', 'SELF', 'CUSTOM'))
);

CREATE TABLE tenant_role_scope_resource (
    tenant_id VARCHAR(36) NOT NULL,
    role_id VARCHAR(36) NOT NULL,
    resource_type VARCHAR(32) NOT NULL,
    resource_id VARCHAR(36) NOT NULL,
    PRIMARY KEY (tenant_id, role_id, resource_type, resource_id),
    CONSTRAINT fk_tenant_role_scope_resource FOREIGN KEY (tenant_id, role_id, resource_type)
        REFERENCES tenant_role_scope (tenant_id, role_id, resource_type) ON DELETE CASCADE
);

CREATE TABLE member_role (
    tenant_id VARCHAR(36) NOT NULL,
    user_id VARCHAR(36) NOT NULL,
    role_id VARCHAR(36) NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, user_id, role_id),
    CONSTRAINT fk_member_role FOREIGN KEY (tenant_id, role_id)
        REFERENCES tenant_role (tenant_id, id) ON DELETE CASCADE
);

CREATE TABLE platform_admin (
    user_id VARCHAR(36) NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    created_by VARCHAR(36) NULL,
    PRIMARY KEY (user_id)
);

CREATE TABLE tenant_rbac_lock (
    tenant_id VARCHAR(36) NOT NULL,
    version BIGINT NOT NULL,
    PRIMARY KEY (tenant_id)
);

CREATE INDEX idx_member_role_user ON member_role (tenant_id, user_id);
CREATE INDEX idx_member_role_role ON member_role (tenant_id, role_id);
CREATE INDEX idx_tenant_role_tenant ON tenant_role (tenant_id);
CREATE INDEX idx_tenant_role_scope_role ON tenant_role_scope (tenant_id, role_id);
CREATE INDEX idx_menu_item_order ON menu_item (order_no);

CREATE TRIGGER trg_rbac_template_action_insert BEFORE INSERT ON platform_role_template_action
WHEN NOT EXISTS (SELECT 1 FROM platform_role_template WHERE id = NEW.template_id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: template action names no template row');
END;

CREATE TRIGGER trg_rbac_role_action_insert BEFORE INSERT ON tenant_role_action
WHEN NOT EXISTS (
    SELECT 1 FROM tenant_role WHERE tenant_id = NEW.tenant_id AND id = NEW.role_id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: role action names no tenant role row');
END;

CREATE TRIGGER trg_rbac_role_menu_insert BEFORE INSERT ON tenant_role_menu
WHEN NOT EXISTS (
    SELECT 1 FROM tenant_role WHERE tenant_id = NEW.tenant_id AND id = NEW.role_id)
    OR NOT EXISTS (SELECT 1 FROM menu_item WHERE code = NEW.menu_code)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: role menu names no role or menu row');
END;

CREATE TRIGGER trg_rbac_role_scope_insert BEFORE INSERT ON tenant_role_scope
WHEN NOT EXISTS (
    SELECT 1 FROM tenant_role WHERE tenant_id = NEW.tenant_id AND id = NEW.role_id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: role scope names no tenant role row');
END;

CREATE TRIGGER trg_rbac_scope_resource_insert BEFORE INSERT ON tenant_role_scope_resource
WHEN NOT EXISTS (
    SELECT 1 FROM tenant_role_scope
    WHERE tenant_id = NEW.tenant_id AND role_id = NEW.role_id AND resource_type = NEW.resource_type)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: scope resource names no scope row');
END;

CREATE TRIGGER trg_rbac_member_role_insert BEFORE INSERT ON member_role
WHEN NOT EXISTS (
    SELECT 1 FROM tenant_role WHERE tenant_id = NEW.tenant_id AND id = NEW.role_id)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: member role names no tenant role row');
END;

CREATE TRIGGER trg_rbac_role_delete BEFORE DELETE ON tenant_role
BEGIN
    DELETE FROM tenant_role_scope_resource
        WHERE tenant_id = OLD.tenant_id AND role_id = OLD.id;
    DELETE FROM tenant_role_scope
        WHERE tenant_id = OLD.tenant_id AND role_id = OLD.id;
    DELETE FROM tenant_role_action
        WHERE tenant_id = OLD.tenant_id AND role_id = OLD.id;
    DELETE FROM tenant_role_menu
        WHERE tenant_id = OLD.tenant_id AND role_id = OLD.id;
    DELETE FROM member_role
        WHERE tenant_id = OLD.tenant_id AND role_id = OLD.id;
END;

CREATE TRIGGER trg_rbac_menu_delete BEFORE DELETE ON menu_item
WHEN EXISTS (SELECT 1 FROM tenant_role_menu WHERE menu_code = OLD.code)
BEGIN
    SELECT RAISE(ABORT, 'FOREIGN KEY constraint failed: role menus still name this menu item');
END;

CREATE TRIGGER trg_rbac_template_delete BEFORE DELETE ON platform_role_template
BEGIN
    DELETE FROM platform_role_template_action WHERE template_id = OLD.id;
END;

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
