-- V69: the Swarm cluster lifecycle verbs (M6b-3).
--
-- The action column is a foreign key into audit_action, so each new verb is one INSERT per dialect.
INSERT INTO audit_action (code) VALUES ('docker.swarm.init');
INSERT INTO audit_action (code) VALUES ('docker.swarm.join');
INSERT INTO audit_action (code) VALUES ('docker.swarm.leave');
INSERT INTO audit_action (code) VALUES ('docker.swarm.node.update');
INSERT INTO audit_action (code) VALUES ('docker.swarm.node.remove');
