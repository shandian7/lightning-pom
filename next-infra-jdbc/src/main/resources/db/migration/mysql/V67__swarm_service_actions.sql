-- V67: the Swarm service-change verbs (M6b-2).
--
-- The action column is a foreign key into audit_action, so each new verb is one INSERT per dialect.
-- The two-level permission itself (MANAGE_DOCKER_SWARM_SERVICE) needs no row here: the built-in roles' action
-- rows are seeded from RoleBasedAuthorizer.GRANTS at bootstrap, so a restart grants it to owner and operator.
INSERT INTO audit_action (code) VALUES ('docker.swarm.service.remove');
INSERT INTO audit_action (code) VALUES ('docker.swarm.service.image_update');
