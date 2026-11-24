-- V77: the alert page and its three buttons (M9-6, T257).
--
-- A page is visible to every built-in role; a button is granted to the roles that already hold its action.
-- The role_menu rows are written for existing tenants here because the bootstrap is idempotent per role and
-- would not add a menu to a role that already exists.

INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES
    ('alerts', 'PAGE', NULL, '#/alerts', 'menu.alerts', NULL, 10),
    ('alerts.rule.write', 'BUTTON', 'alerts', NULL, 'menu.alerts.rule', 'MANAGE_ALERTS', 24),
    ('alerts.channel.write', 'BUTTON', 'alerts', NULL, 'menu.alerts.channel', 'MANAGE_ALERT_CHANNELS', 25),
    ('alerts.delivery.resend', 'BUTTON', 'alerts', NULL, 'menu.alerts.resend', 'MANAGE_ALERTS', 26);

INSERT INTO tenant_role_menu (tenant_id, role_id, menu_code)
SELECT tenant_id, id, 'alerts' FROM tenant_role;

INSERT INTO tenant_role_menu (tenant_id, role_id, menu_code)
SELECT tenant_id, id, 'alerts.rule.write' FROM tenant_role WHERE slug IN ('owner', 'operator');

INSERT INTO tenant_role_menu (tenant_id, role_id, menu_code)
SELECT tenant_id, id, 'alerts.channel.write' FROM tenant_role WHERE slug = 'owner';

INSERT INTO tenant_role_menu (tenant_id, role_id, menu_code)
SELECT tenant_id, id, 'alerts.delivery.resend' FROM tenant_role WHERE slug IN ('owner', 'operator');
