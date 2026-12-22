-- V138: split pipeline operation from definition editing.
--
-- RUN_PIPELINES and CANCEL_PIPELINES now carry start/rerun/pause/resume and cancel; the definition pen
-- (MANAGE_PIPELINES, MANAGE_PIPELINE_CHAINS, MANAGE_PIPELINE_TEMPLATES) becomes owner-only. Trigger
-- management gets its own action so an operator who may start a run may keep its schedule.

UPDATE menu_item SET action_code = 'RUN_PIPELINES' WHERE code = 'pipelines.run';
UPDATE menu_item SET action_code = 'CANCEL_PIPELINES' WHERE code = 'pipelines.cancel';
UPDATE menu_item SET action_code = 'RUN_PIPELINES' WHERE code = 'pipelines.rerun';

INSERT INTO tenant_role_action (tenant_id, role_id, action)
SELECT tenant_id, id, 'RUN_PIPELINES' FROM tenant_role
WHERE template_id IN ('00000000-0000-0000-0000-000000000001', '00000000-0000-0000-0000-000000000002');

INSERT INTO tenant_role_action (tenant_id, role_id, action)
SELECT tenant_id, id, 'CANCEL_PIPELINES' FROM tenant_role
WHERE template_id IN ('00000000-0000-0000-0000-000000000001', '00000000-0000-0000-0000-000000000002');

INSERT INTO tenant_role_action (tenant_id, role_id, action)
SELECT tenant_id, id, 'MANAGE_PIPELINE_TRIGGERS' FROM tenant_role
WHERE template_id IN ('00000000-0000-0000-0000-000000000001', '00000000-0000-0000-0000-000000000002');

DELETE FROM tenant_role_action
WHERE action IN ('MANAGE_PIPELINES', 'MANAGE_PIPELINE_CHAINS', 'MANAGE_PIPELINE_TEMPLATES')
  AND role_id IN (SELECT id FROM tenant_role WHERE template_id = '00000000-0000-0000-0000-000000000002');

DELETE FROM tenant_role_menu
WHERE menu_code IN ('pipelines.create', 'pipelines.edit', 'pipelines.delete', 'pipelines.copy')
  AND role_id IN (SELECT id FROM tenant_role WHERE template_id = '00000000-0000-0000-0000-000000000002');
