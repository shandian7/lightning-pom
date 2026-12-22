-- V94: service name uniqueness and the service verbs (M14-3, T288). The same index and six verbs as MySQL;
-- SQLite needs no engine suffix. One service name per (tenant, agent); the service store witnesses the clash.

CREATE UNIQUE INDEX uq_service_definition_name ON service_definition (tenant_id, agent_id, name);

INSERT INTO audit_action (code) VALUES ('service.create');
INSERT INTO audit_action (code) VALUES ('service.update');
INSERT INTO audit_action (code) VALUES ('service.delete');
INSERT INTO audit_action (code) VALUES ('service.start');
INSERT INTO audit_action (code) VALUES ('service.stop');
INSERT INTO audit_action (code) VALUES ('service.restart');