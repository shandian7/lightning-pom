-- V95: the log-clear verb (M14-4, T289). The same single INSERT as MySQL; SQLite needs no engine suffix.

INSERT INTO audit_action (code) VALUES ('service.logs.clear');
