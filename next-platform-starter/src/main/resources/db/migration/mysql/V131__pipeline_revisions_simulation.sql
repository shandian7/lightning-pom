-- V131: immutable definition revisions and bounded simulation results.

SET SESSION group_concat_max_len = 4194304;

CREATE TABLE pipeline_definition_revision (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    definition_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    version INTEGER NOT NULL,
    definition_json LONGTEXT NOT NULL,
    change_summary VARCHAR(400) NULL,
    created_by VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    created_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, definition_id, version),
    CONSTRAINT fk_pipeline_revision_definition FOREIGN KEY (tenant_id, definition_id)
        REFERENCES pipeline_definition (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_pipeline_revision_size CHECK (octet_length(definition_json) <= 4194304)
) ENGINE = InnoDB;

CREATE INDEX idx_pipeline_revision_created
    ON pipeline_definition_revision (tenant_id, definition_id, created_at_epoch_millis);

INSERT INTO pipeline_definition_revision (
    tenant_id, definition_id, version, definition_json, change_summary, created_by, created_at_epoch_millis)
SELECT d.tenant_id, d.id, 1,
    JSON_OBJECT(
        'name', d.name,
        'description', d.description,
        'enabled', IF(d.enabled, TRUE, FALSE),
        'definitionVersion', d.definition_version,
        'deliveryFailureAffectsRun', FALSE,
        'stages', COALESCE((
            SELECT CAST(CONCAT(
                '[',
                GROUP_CONCAT(JSON_OBJECT(
                    'stageKey', s.stage_key,
                    'kind', s.kind,
                    'positionIndex', s.position_index,
                    'configVersion', s.config_version,
                    'config', CAST(s.config_json AS JSON),
                    'failurePolicy', s.failure_policy,
                    'runIf', s.run_if,
                    'timeoutSeconds', s.timeout_seconds,
                    'enabled', IF(s.enabled, TRUE, FALSE),
                    'parallelGroup', s.parallel_group,
                    'dependsOn', CAST(s.depends_on_json AS JSON),
                    'orchestration', CAST(s.orchestration_json AS JSON)
                ) ORDER BY s.position_index SEPARATOR ','),
                ']'
            ) AS JSON)
            FROM pipeline_stage_definition s
            WHERE s.tenant_id = d.tenant_id AND s.definition_id = d.id
        ), JSON_ARRAY()),
        'options', JSON_OBJECT(
            'formatVersion', d.definition_format_version,
            'maxParallelStages', d.max_parallel_stages,
            'maxParallelInstances', d.max_parallel_instances,
            'defaultFailurePolicy', d.default_failure_policy,
            'runTimeoutSeconds', d.run_timeout_seconds,
            'parameters', CAST(d.parameters_json AS JSON),
            'concurrency', CASE WHEN d.concurrency_json = '{}' THEN NULL ELSE CAST(d.concurrency_json AS JSON) END
        )
    ),
    NULL, d.created_by, d.created_at_epoch_millis
FROM pipeline_definition d;

CREATE TABLE pipeline_simulation (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    definition_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    request_json LONGTEXT NOT NULL,
    result_json LONGTEXT NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    expires_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT fk_pipeline_simulation_definition FOREIGN KEY (tenant_id, definition_id)
        REFERENCES pipeline_definition (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_pipeline_simulation_request CHECK (octet_length(request_json) <= 1048576),
    CONSTRAINT ck_pipeline_simulation_result CHECK (octet_length(result_json) <= 4194304)
) ENGINE = InnoDB;

CREATE INDEX idx_pipeline_simulation_expiry ON pipeline_simulation (expires_at_epoch_millis);

INSERT INTO audit_action (code) VALUES ('pipeline.revision.restore');
INSERT INTO audit_action (code) VALUES ('pipeline.simulate');
