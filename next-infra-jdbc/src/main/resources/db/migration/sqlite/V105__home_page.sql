-- V105: the console's front page.
--
-- The console used to open on the machine roster; a sign-in now lands on a page that puts the tenant's health,
-- its week/month shape, the fleet and the alerts next to each other. Like every other page it is visible to
-- the built-in roles, so the row and its role grants are written for existing tenants here.

INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES
    ('home', 'PAGE', NULL, '#/home', 'menu.home', NULL, 0);

INSERT INTO tenant_role_menu (tenant_id, role_id, menu_code)
SELECT tenant_id, id, 'home' FROM tenant_role;
