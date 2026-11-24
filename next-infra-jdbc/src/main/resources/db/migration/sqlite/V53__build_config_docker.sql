-- V53: container builds on a configuration (T228, roadmap M7-6).
--
-- Three columns rather than a second table: a container build is the same configuration with a different
-- executor, and the run row, the history and the audit verbs are shared. The default keeps every row written
-- before this migration a shell build, which is exactly what it was.
--
-- One ALTER per column on one line each: BoundedColumnInventoryTest reads added columns from that shape. The
-- cross-column rule (a DOCKER row has a tag, a SHELL row has neither field) lives in BuildConfig, where the
-- error can name the field an operator mistyped; the column CHECK only refuses a value no reader can place.

ALTER TABLE build_config ADD COLUMN build_type VARCHAR(16) NOT NULL DEFAULT 'SHELL' CHECK (build_type IN ('SHELL', 'DOCKER'));
ALTER TABLE build_config ADD COLUMN dockerfile VARCHAR(256) NULL;
ALTER TABLE build_config ADD COLUMN image_tag VARCHAR(255) NULL;
