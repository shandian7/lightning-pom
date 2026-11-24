-- V107: the command deny policy's refusal verb (P2#15), so a refused argv is a first-class audit event.
INSERT INTO audit_action (code) VALUES ('command.rejected');
