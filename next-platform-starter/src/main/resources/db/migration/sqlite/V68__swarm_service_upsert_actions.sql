-- V68: the whole-service upsert verbs (M6b-2).
--
-- The action column is a foreign key into audit_action, so each new verb is one INSERT per dialect.
INSERT INTO audit_action (code) VALUES ('docker.swarm.service.create');
INSERT INTO audit_action (code) VALUES ('docker.swarm.service.update');
