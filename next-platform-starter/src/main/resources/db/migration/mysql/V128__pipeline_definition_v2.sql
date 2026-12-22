-- V128: declarative pipeline definitions and tenant-local template metadata.

ALTER TABLE pipeline_definition
    ADD COLUMN definition_format_version INTEGER NOT NULL DEFAULT 1;
ALTER TABLE pipeline_definition
    ADD COLUMN max_parallel_stages INTEGER NOT NULL DEFAULT 8;
ALTER TABLE pipeline_definition
    ADD COLUMN max_parallel_instances INTEGER NOT NULL DEFAULT 100;
ALTER TABLE pipeline_definition
    ADD COLUMN default_failure_policy VARCHAR(16) NOT NULL DEFAULT 'STOP_PIPELINE';
ALTER TABLE pipeline_definition
    ADD COLUMN run_timeout_seconds INTEGER NOT NULL DEFAULT 86400;
ALTER TABLE pipeline_definition
    ADD COLUMN parameters_json LONGTEXT NOT NULL DEFAULT ('[]');
ALTER TABLE pipeline_definition
    ADD COLUMN concurrency_json LONGTEXT NOT NULL DEFAULT ('{}');

UPDATE pipeline_definition SET parameters_json = '[]', concurrency_json = '{}';

ALTER TABLE pipeline_stage_definition
    ADD COLUMN depends_on_json LONGTEXT NOT NULL DEFAULT ('[]');
ALTER TABLE pipeline_stage_definition
    ADD COLUMN orchestration_json LONGTEXT NOT NULL DEFAULT ('{}');

UPDATE pipeline_stage_definition SET depends_on_json = '[]', orchestration_json = '{}';

ALTER TABLE pipeline_template
    ADD COLUMN definition_format_version INTEGER NOT NULL DEFAULT 1;
ALTER TABLE pipeline_template
    ADD COLUMN max_parallel_stages INTEGER NOT NULL DEFAULT 8;
ALTER TABLE pipeline_template
    ADD COLUMN max_parallel_instances INTEGER NOT NULL DEFAULT 100;
ALTER TABLE pipeline_template
    ADD COLUMN default_failure_policy VARCHAR(16) NOT NULL DEFAULT 'STOP_PIPELINE';
ALTER TABLE pipeline_template
    ADD COLUMN run_timeout_seconds INTEGER NOT NULL DEFAULT 86400;
ALTER TABLE pipeline_template
    ADD COLUMN parameters_json LONGTEXT NOT NULL DEFAULT ('[]');
ALTER TABLE pipeline_template
    ADD COLUMN concurrency_json LONGTEXT NOT NULL DEFAULT ('{}');

UPDATE pipeline_template SET parameters_json = '[]', concurrency_json = '{}';
UPDATE pipeline_definition SET default_failure_policy = 'STOP' WHERE definition_format_version = 1;
UPDATE pipeline_template SET default_failure_policy = 'STOP' WHERE definition_format_version = 1;

INSERT INTO audit_action (code) VALUES ('pipeline.graph.upgrade');
INSERT INTO audit_action (code) VALUES ('pipeline.validate');
