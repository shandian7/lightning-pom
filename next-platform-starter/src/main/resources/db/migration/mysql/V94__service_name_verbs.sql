-- V94: service name uniqueness and the service verbs (M14-3, T288).
--
-- One service name per (tenant, agent): two machines may each run a "web", but one machine may not have two
-- services spelled the same. V93 left the index off because M14-1 had no writer that could witness a collision;
-- the service store is that writer now, and JdbcServiceDefinitionStoreTest plants the clash.
--
-- The action column is a foreign key into audit_action, so each new verb is one INSERT per dialect.

CREATE UNIQUE INDEX uq_service_definition_name ON service_definition (tenant_id, agent_id, name);

INSERT INTO audit_action (code) VALUES ('service.create');
INSERT INTO audit_action (code) VALUES ('service.update');
INSERT INTO audit_action (code) VALUES ('service.delete');
INSERT INTO audit_action (code) VALUES ('service.start');
INSERT INTO audit_action (code) VALUES ('service.stop');
INSERT INTO audit_action (code) VALUES ('service.restart');