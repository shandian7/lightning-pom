-- V111: make the shared RBAC lock available to every tenant and remove dynamic grants whose
-- membership row is already gone. Disabled accounts keep their roles so reinstatement is reversible.

INSERT INTO tenant_rbac_lock (tenant_id, version)
SELECT t.id, 0 FROM tenant t
WHERE NOT EXISTS (SELECT 1 FROM tenant_rbac_lock l WHERE l.tenant_id = t.id);

INSERT INTO tenant_rbac_lock (tenant_id, version)
SELECT DISTINCT m.tenant_id, 0 FROM app_membership m
WHERE NOT EXISTS (SELECT 1 FROM tenant_rbac_lock l WHERE l.tenant_id = m.tenant_id);

DELETE mr FROM member_role mr
LEFT JOIN app_membership m ON m.tenant_id = mr.tenant_id AND m.user_id = mr.user_id
WHERE m.user_id IS NULL;
