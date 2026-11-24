-- V66: the credential key rotation verb (roadmap D3).
--
-- The action column is a foreign key into audit_action, so a new verb is one INSERT per dialect.
INSERT INTO audit_action (code) VALUES ('credential.rotate');