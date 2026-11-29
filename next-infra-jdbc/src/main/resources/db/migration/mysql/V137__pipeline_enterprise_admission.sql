ALTER TABLE pipeline_run DROP INDEX uq_pipeline_run_key_active;

INSERT INTO audit_action (code) VALUES ('pipeline.queue.admit');
INSERT INTO audit_action (code) VALUES ('pipeline.queue.expire');
INSERT INTO audit_action (code) VALUES ('pipeline.queue.cancel');
INSERT INTO audit_action (code) VALUES ('pipeline.quota.update');
INSERT INTO audit_action (code) VALUES ('pipeline.grant.read');
INSERT INTO audit_action (code) VALUES ('pipeline.grant.expire');

INSERT INTO pipeline_concurrency_policy
    (tenant_id, scope, scope_key, max_active_runs, max_active_stages, weight, version, updated_by, updated_at_epoch_millis)
VALUES ('00000000-0000-0000-0000-000000000000', 'GLOBAL', '*', 500, 2000, 1, 1, 'system', 0);

INSERT INTO pipeline_concurrency_policy
    (tenant_id, scope, scope_key, max_active_runs, max_active_stages, weight, version, updated_by, updated_at_epoch_millis)
SELECT id, 'TENANT', id, 50, 200, 1, 1, 'system', 0 FROM tenant;

CREATE INDEX idx_pipeline_queue_wait ON pipeline_queue_item (state, expires_at_epoch_millis, queued_at_epoch_millis);
