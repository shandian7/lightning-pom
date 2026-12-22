-- V95: the log-clear verb (M14-4, T289).
--
-- Clearing a service's output destroys the only evidence of why a process failed, so the act enters the
-- chain even though the output itself never does. One INSERT per dialect, like every verb since V43.

INSERT INTO audit_action (code) VALUES ('service.logs.clear');
