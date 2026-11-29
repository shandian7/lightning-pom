-- V141: buttons for chains, cross-tenant grants, templates and platform quota.
--
-- V130/V135 shipped the actions and the routes but no menu rows, so an existing installation could not
-- grant the chain, grant or template pen to an owner. This migration adds the four buttons and backfills
-- the three owner-only actions for tenants created before RoleBasedAuthorizer knew them. Quota stays
-- platform-only: it is never seeded into a tenant role.

INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES
    ('pipelines.chains', 'BUTTON', 'pipelines', NULL, 'menu.pipelines.chains', 'MANAGE_PIPELINE_CHAINS', 40),
    ('pipelines.grants', 'BUTTON', 'pipelines', NULL, 'menu.pipelines.grants', 'MANAGE_PIPELINE_GRANTS', 41),
    ('pipelines.templates', 'BUTTON', 'pipelines', NULL, 'menu.pipelines.templates', 'MANAGE_PIPELINE_TEMPLATES', 42),
    ('pipelines.quota', 'BUTTON', 'pipelines', NULL, 'menu.pipelines.quota', 'MANAGE_PIPELINE_QUOTA', 43);

INSERT OR IGNORE INTO tenant_role_action (tenant_id, role_id, action)
SELECT tenant_id, id, 'MANAGE_PIPELINE_CHAINS' FROM tenant_role
WHERE template_id = '00000000-0000-0000-0000-000000000001';
INSERT OR IGNORE INTO tenant_role_action (tenant_id, role_id, action)
SELECT tenant_id, id, 'MANAGE_PIPELINE_GRANTS' FROM tenant_role
WHERE template_id = '00000000-0000-0000-0000-000000000001';
INSERT OR IGNORE INTO tenant_role_action (tenant_id, role_id, action)
SELECT tenant_id, id, 'MANAGE_PIPELINE_TEMPLATES' FROM tenant_role
WHERE template_id = '00000000-0000-0000-0000-000000000001';

INSERT OR IGNORE INTO tenant_role_menu (tenant_id, role_id, menu_code)
SELECT tenant_id, id, 'pipelines.chains' FROM tenant_role
WHERE template_id = '00000000-0000-0000-0000-000000000001';
INSERT OR IGNORE INTO tenant_role_menu (tenant_id, role_id, menu_code)
SELECT tenant_id, id, 'pipelines.grants' FROM tenant_role
WHERE template_id = '00000000-0000-0000-0000-000000000001';
INSERT OR IGNORE INTO tenant_role_menu (tenant_id, role_id, menu_code)
SELECT tenant_id, id, 'pipelines.templates' FROM tenant_role
WHERE template_id = '00000000-0000-0000-0000-000000000001';

INSERT OR IGNORE INTO platform_role_template_action (template_id, action)
SELECT id, 'MANAGE_PIPELINE_CHAINS' FROM platform_role_template
WHERE id = '00000000-0000-0000-0000-000000000001';
INSERT OR IGNORE INTO platform_role_template_action (template_id, action)
SELECT id, 'MANAGE_PIPELINE_GRANTS' FROM platform_role_template
WHERE id = '00000000-0000-0000-0000-000000000001';
INSERT OR IGNORE INTO platform_role_template_action (template_id, action)
SELECT id, 'MANAGE_PIPELINE_TEMPLATES' FROM platform_role_template
WHERE id = '00000000-0000-0000-0000-000000000001';
