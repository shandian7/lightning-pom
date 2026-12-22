-- V61: the RBAC writers' audit verbs (D1 slice 3).
--
-- The roles are auditable from the moment their write API exists; the verbs are added here, with the
-- writers, rather than in V60 where audit_action would have held rows no class could append.
INSERT INTO audit_action (code) VALUES
    ('rbac.role.create'),
    ('rbac.role.update'),
    ('rbac.role.delete'),
    ('rbac.member.roles'),
    ('platform.admin.grant'),
    ('platform.admin.revoke');
