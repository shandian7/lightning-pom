-- V109: the download-only precheck is gone. Its package name and version were the last operator-typed
-- step in the upgrade path; the upgrade centre now checks and installs from the release channel. The
-- table only ever recorded those hand-typed checks, so it goes with the feature.
DROP TABLE IF EXISTS system_upgrade_check;
DELETE FROM audit_action WHERE code = 'system.upgrade.precheck';
