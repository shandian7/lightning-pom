-- V52: the two verbs a build run writes (T226, roadmap M7-5).
--
-- audit_action is the chain's vocabulary and a foreign key from audit_event.action: a verb written by code
-- but absent here is a row the chain refuses. Starting a run and stopping one are the two events an operator
-- causes; the run's terminal is evidence in its own row, not a third verb - a build that fails is not an
-- action somebody took.

INSERT INTO audit_action (code) VALUES
    ('build.run'),
    ('build.cancel');
