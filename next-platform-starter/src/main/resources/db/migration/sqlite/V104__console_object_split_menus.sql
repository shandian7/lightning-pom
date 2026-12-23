-- V104: the console's object split retires two top-level pages and gives the registry credentials one.
--
-- `enroll` and `transfers` were pages of their own only because the console had no object to hang them on;
-- enrollment and revocation are actions on a machine, and a transfer ledger is read per agent. The pages go,
-- the buttons stay: agents.enroll / agents.revoke were already children of `agents`, and transfers.cancel is
-- re-parented to `agents` so the ledger on the machine page keeps its gate.
--
-- The registry credentials were a tab inside one machine's Docker card while being tenant-wide, so they get
-- a page of their own. The routes answer OWNER only, so the page and its two buttons are granted to OWNER.

DELETE FROM tenant_role_menu WHERE menu_code IN ('enroll', 'transfers');
DELETE FROM menu_item WHERE code IN ('enroll', 'transfers');

DELETE FROM tenant_role_menu WHERE menu_code = 'transfers.cancel';
DELETE FROM menu_item WHERE code = 'transfers.cancel';

INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES
    ('transfers.cancel', 'BUTTON', 'agents', NULL, 'menu.transfers.cancel', 'CANCEL_TRANSFER', 21);

INSERT INTO tenant_role_menu (tenant_id, role_id, menu_code)
SELECT tenant_id, id, 'transfers.cancel' FROM tenant_role WHERE slug IN ('owner', 'operator');

INSERT INTO menu_item (code, kind, parent_code, route, title_key, action_code, order_no) VALUES
    ('registries', 'PAGE', NULL, '#/registries', 'menu.registries', NULL, 11),
    ('registries.create', 'BUTTON', 'registries', NULL, 'menu.registries.create', 'MANAGE_DOCKER_REGISTRY', 28),
    ('registries.delete', 'BUTTON', 'registries', NULL, 'menu.registries.delete', 'MANAGE_DOCKER_REGISTRY', 29);

INSERT INTO tenant_role_menu (tenant_id, role_id, menu_code)
SELECT tenant_id, id, 'registries' FROM tenant_role WHERE slug = 'owner';

INSERT INTO tenant_role_menu (tenant_id, role_id, menu_code)
SELECT tenant_id, id, 'registries.create' FROM tenant_role WHERE slug = 'owner';

INSERT INTO tenant_role_menu (tenant_id, role_id, menu_code)
SELECT tenant_id, id, 'registries.delete' FROM tenant_role WHERE slug = 'owner';
