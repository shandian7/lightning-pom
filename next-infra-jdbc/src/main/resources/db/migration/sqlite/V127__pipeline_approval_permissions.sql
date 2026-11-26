-- V127: approval action and button for pipeline gates.

INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no)
VALUES ('pipelines.approve', 'BUTTON', 'pipelines', NULL, 'menu.pipelines.approve', 'APPROVE_PIPELINES', 39);

INSERT INTO tenant_role_menu (tenant_id, role_id, menu_code)
SELECT tenant_id, id, 'pipelines.approve' FROM tenant_role
WHERE template_id IN ('00000000-0000-0000-0000-000000000001', '00000000-0000-0000-0000-000000000002');

INSERT INTO tenant_role_action (tenant_id, role_id, action)
SELECT tenant_id, id, 'APPROVE_PIPELINES' FROM tenant_role
WHERE template_id IN ('00000000-0000-0000-0000-000000000001', '00000000-0000-0000-0000-000000000002');
