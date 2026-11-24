-- V73: the alert rule verbs (M9-2, T253).
--
-- The action column is a foreign key into audit_action, so each new verb is one INSERT per dialect.
INSERT INTO audit_action (code) VALUES ('alert.rule.create');
INSERT INTO audit_action (code) VALUES ('alert.rule.update');
INSERT INTO audit_action (code) VALUES ('alert.rule.delete');
INSERT INTO audit_action (code) VALUES ('alert.rule.silence');
