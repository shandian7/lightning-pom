-- V143: the action that lets a caller choose a command's environment.
--
-- The action did not exist before, so the roles that may dispatch a command could not hold it and
-- nobody could be granted it. This gives it to the same two roles that may dispatch, for the roles
-- that exist now and for the templates a tenant created later is seeded from.
--
-- Expand only: rows are added, nothing is removed, and the action column is a name the code owns,
-- so an older release reading these rows sees one more granted action rather than a broken row.

INSERT OR IGNORE INTO tenant_role_action (tenant_id, role_id, action)
SELECT tenant_id, id, 'COMMAND_ENVIRONMENT' FROM tenant_role
WHERE template_id IN ('00000000-0000-0000-0000-000000000001', '00000000-0000-0000-0000-000000000002');

INSERT OR IGNORE INTO platform_role_template_action (template_id, action)
SELECT id, 'COMMAND_ENVIRONMENT' FROM platform_role_template
WHERE id IN ('00000000-0000-0000-0000-000000000001', '00000000-0000-0000-0000-000000000002');
