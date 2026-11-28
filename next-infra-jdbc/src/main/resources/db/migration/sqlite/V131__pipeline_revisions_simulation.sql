-- V131: immutable definition revisions and bounded simulation results.

CREATE TABLE pipeline_definition_revision (
    tenant_id VARCHAR(36) NOT NULL,
    definition_id VARCHAR(36) NOT NULL,
    version INTEGER NOT NULL,
    definition_json TEXT NOT NULL,
    change_summary VARCHAR(400),
    created_by VARCHAR(64) NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, definition_id, version),
    CONSTRAINT fk_pipeline_revision_definition FOREIGN KEY (tenant_id, definition_id)
        REFERENCES pipeline_definition (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_pipeline_revision_size CHECK (length(definition_json) <= 4194304)
);

CREATE INDEX idx_pipeline_revision_created
    ON pipeline_definition_revision (tenant_id, definition_id, created_at_epoch_millis);

INSERT INTO pipeline_definition_revision (
    tenant_id, definition_id, version, definition_json, change_summary, created_by, created_at_epoch_millis)
SELECT d.tenant_id, d.id, 1,
    json_object(
        'name', d.name,
        'description', d.description,
        'enabled', json(CASE WHEN d.enabled THEN 'true' ELSE 'false' END),
        'definitionVersion', d.definition_version,
        'deliveryFailureAffectsRun', json('false'),
        'stages', json(COALESCE((
            SELECT json_group_array(json_object(
                'stageKey', s.stage_key,
                'kind', s.kind,
                'positionIndex', s.position_index,
                'configVersion', s.config_version,
                'config', json(s.config_json),
                'failurePolicy', s.failure_policy,
                'runIf', s.run_if,
                'timeoutSeconds', s.timeout_seconds,
                'enabled', json(CASE WHEN s.enabled THEN 'true' ELSE 'false' END),
                'parallelGroup', s.parallel_group,
                'dependsOn', json(s.depends_on_json),
                'orchestration', json(s.orchestration_json)
            ))
            FROM (
                SELECT * FROM pipeline_stage_definition
                WHERE tenant_id = d.tenant_id AND definition_id = d.id
                ORDER BY position_index
            ) s
        ), '[]')),
        'options', json_object(
            'formatVersion', d.definition_format_version,
            'maxParallelStages', d.max_parallel_stages,
            'maxParallelInstances', d.max_parallel_instances,
            'defaultFailurePolicy', d.default_failure_policy,
            'runTimeoutSeconds', d.run_timeout_seconds,
            'parameters', json(d.parameters_json),
            'concurrency', CASE WHEN d.concurrency_json = '{}' THEN NULL ELSE json(d.concurrency_json) END
        )
    ),
    NULL, d.created_by, d.created_at_epoch_millis
FROM pipeline_definition d;

CREATE TABLE pipeline_simulation (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    definition_id VARCHAR(36) NOT NULL,
    request_json TEXT NOT NULL,
    result_json TEXT NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    expires_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT fk_pipeline_simulation_definition FOREIGN KEY (tenant_id, definition_id)
        REFERENCES pipeline_definition (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT ck_pipeline_simulation_request CHECK (length(request_json) <= 1048576),
    CONSTRAINT ck_pipeline_simulation_result CHECK (length(result_json) <= 4194304)
);

CREATE INDEX idx_pipeline_simulation_expiry ON pipeline_simulation (expires_at_epoch_millis);

INSERT INTO audit_action (code) VALUES ('pipeline.revision.restore');
INSERT INTO audit_action (code) VALUES ('pipeline.simulate');
