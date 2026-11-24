-- V71: the alert channel verbs (M9-1, T252).
--
-- The action column is a foreign key into audit_action, so each new verb is one INSERT per dialect.
INSERT INTO audit_action (code) VALUES ('alert.channel.create');
INSERT INTO audit_action (code) VALUES ('alert.channel.update');
INSERT INTO audit_action (code) VALUES ('alert.channel.delete');
INSERT INTO audit_action (code) VALUES ('alert.channel.test');
