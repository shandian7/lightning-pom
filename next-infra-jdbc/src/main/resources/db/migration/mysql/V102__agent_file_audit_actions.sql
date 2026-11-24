-- V102: the write face's own audit verbs (M15-9), so the action identifies the class that recorded it.
INSERT INTO audit_action (code) VALUES ('agent.file.write');
INSERT INTO audit_action (code) VALUES ('agent.file.rename');
INSERT INTO audit_action (code) VALUES ('agent.file.delete');
INSERT INTO audit_action (code) VALUES ('agent.file.chmod');
