-- V46: docker.exec joins the audit action vocabulary.
--
-- The interactive exec slice introduced the one Docker operation whose lifetime is a session rather than a
-- request: a process is opened, driven and then ended. The chain records that open exactly once - the container,
-- the user the process runs as and a bounded summary of its argv - because "who opened a shell in that container"
-- is the question an operator brings to the chain afterwards. What was typed into it and what it printed are
-- deliberately not recorded, so those frames never become chain evidence.
--
-- The table and its foreign key came with V43. This migration only appends the one row; the triggers V43 installs
-- make that row the only verbs a connection will accept, whether or not it enabled PRAGMA foreign_keys.
--
-- AuditActionVocabularyInventoryTest reads every "INSERT INTO audit_action (code) VALUES" in version order, so
-- this file and the Java constant on OpenDockerExecUseCase have to move together.

INSERT INTO audit_action (code) VALUES
    ('docker.exec');
