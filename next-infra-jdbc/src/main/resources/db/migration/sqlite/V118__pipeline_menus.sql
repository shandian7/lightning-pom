-- V118: pipeline page, buttons and the three action grants. The feature flag filters these at read time.

INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES
    ('pipelines', 'PAGE', NULL, '#/pipelines', 'menu.pipelines', NULL, 6),
    ('pipelines.create', 'BUTTON', 'pipelines', NULL, 'menu.pipelines.create', 'MANAGE_PIPELINES', 30),
    ('pipelines.edit', 'BUTTON', 'pipelines', NULL, 'menu.pipelines.edit', 'MANAGE_PIPELINES', 31),
    ('pipelines.delete', 'BUTTON', 'pipelines', NULL, 'menu.pipelines.delete', 'MANAGE_PIPELINES', 32),
    ('pipelines.copy', 'BUTTON', 'pipelines', NULL, 'menu.pipelines.copy', 'MANAGE_PIPELINES', 33),
    ('pipelines.run', 'BUTTON', 'pipelines', NULL, 'menu.pipelines.run', 'MANAGE_PIPELINES', 34),
    ('pipelines.cancel', 'BUTTON', 'pipelines', NULL, 'menu.pipelines.cancel', 'MANAGE_PIPELINES', 35),
    ('pipelines.rerun', 'BUTTON', 'pipelines', NULL, 'menu.pipelines.rerun', 'MANAGE_PIPELINES', 36),
    ('pipelines.download', 'BUTTON', 'pipelines', NULL, 'menu.pipelines.download', 'READ_PIPELINE_DETAILS', 37),
    ('pipelines.logs', 'BUTTON', 'pipelines', NULL, 'menu.pipelines.logs', 'READ_PIPELINE_DETAILS', 38);

INSERT INTO tenant_role_menu (tenant_id, role_id, menu_code)
SELECT tenant_id, id, 'pipelines' FROM tenant_role;

INSERT INTO tenant_role_menu (tenant_id, role_id, menu_code)
SELECT tenant_id, id, 'pipelines.create' FROM tenant_role
WHERE template_id IN ('00000000-0000-0000-0000-000000000001', '00000000-0000-0000-0000-000000000002');
INSERT INTO tenant_role_menu (tenant_id, role_id, menu_code)
SELECT tenant_id, id, 'pipelines.edit' FROM tenant_role
WHERE template_id IN ('00000000-0000-0000-0000-000000000001', '00000000-0000-0000-0000-000000000002');
INSERT INTO tenant_role_menu (tenant_id, role_id, menu_code)
SELECT tenant_id, id, 'pipelines.delete' FROM tenant_role
WHERE template_id IN ('00000000-0000-0000-0000-000000000001', '00000000-0000-0000-0000-000000000002');
INSERT INTO tenant_role_menu (tenant_id, role_id, menu_code)
SELECT tenant_id, id, 'pipelines.copy' FROM tenant_role
WHERE template_id IN ('00000000-0000-0000-0000-000000000001', '00000000-0000-0000-0000-000000000002');
INSERT INTO tenant_role_menu (tenant_id, role_id, menu_code)
SELECT tenant_id, id, 'pipelines.run' FROM tenant_role
WHERE template_id IN ('00000000-0000-0000-0000-000000000001', '00000000-0000-0000-0000-000000000002');
INSERT INTO tenant_role_menu (tenant_id, role_id, menu_code)
SELECT tenant_id, id, 'pipelines.cancel' FROM tenant_role
WHERE template_id IN ('00000000-0000-0000-0000-000000000001', '00000000-0000-0000-0000-000000000002');
INSERT INTO tenant_role_menu (tenant_id, role_id, menu_code)
SELECT tenant_id, id, 'pipelines.rerun' FROM tenant_role
WHERE template_id IN ('00000000-0000-0000-0000-000000000001', '00000000-0000-0000-0000-000000000002');
INSERT INTO tenant_role_menu (tenant_id, role_id, menu_code)
SELECT tenant_id, id, 'pipelines.download' FROM tenant_role
WHERE template_id IN ('00000000-0000-0000-0000-000000000001', '00000000-0000-0000-0000-000000000002');
INSERT INTO tenant_role_menu (tenant_id, role_id, menu_code)
SELECT tenant_id, id, 'pipelines.logs' FROM tenant_role
WHERE template_id IN ('00000000-0000-0000-0000-000000000001', '00000000-0000-0000-0000-000000000002');

INSERT INTO tenant_role_action (tenant_id, role_id, action)
SELECT tenant_id, id, 'READ_PIPELINES' FROM tenant_role;
INSERT INTO tenant_role_action (tenant_id, role_id, action)
SELECT tenant_id, id, 'READ_PIPELINE_DETAILS' FROM tenant_role
WHERE template_id IN ('00000000-0000-0000-0000-000000000001', '00000000-0000-0000-0000-000000000002');
INSERT INTO tenant_role_action (tenant_id, role_id, action)
SELECT tenant_id, id, 'MANAGE_PIPELINES' FROM tenant_role
WHERE template_id IN ('00000000-0000-0000-0000-000000000001', '00000000-0000-0000-0000-000000000002');
