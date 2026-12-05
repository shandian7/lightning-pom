-- V147: charge each model completion to the tenant that asked for it.
--
-- The AI adapter writes ai.invoke through the same AuditRecorder as every other domain. The action is a
-- foreign key into audit_action, so the row has to be seeded before the first call. Expand only: older
-- readers see one more verb, not a row they cannot name.
INSERT INTO audit_action (code) VALUES ('ai.invoke');
