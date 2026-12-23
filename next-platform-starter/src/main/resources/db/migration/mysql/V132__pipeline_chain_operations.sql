-- V132: same-tenant chain operations retain deleted edges for their event history.

ALTER TABLE pipeline_chain_trigger
    ADD COLUMN deleted_at_epoch_millis BIGINT NULL AFTER enabled;

CREATE INDEX idx_pipeline_chain_trigger_upstream
    ON pipeline_chain_trigger (tenant_id, upstream_definition_id, enabled, deleted_at_epoch_millis);
CREATE INDEX idx_pipeline_chain_trigger_downstream
    ON pipeline_chain_trigger (tenant_id, downstream_definition_id, deleted_at_epoch_millis);
CREATE INDEX idx_pipeline_chain_event_created
    ON pipeline_chain_event (tenant_id, state, created_at_epoch_millis);

INSERT INTO audit_action (code) VALUES ('pipeline.chain.create');
INSERT INTO audit_action (code) VALUES ('pipeline.chain.update');
INSERT INTO audit_action (code) VALUES ('pipeline.chain.delete');
INSERT INTO audit_action (code) VALUES ('pipeline.chain.dispatch');
INSERT INTO audit_action (code) VALUES ('pipeline.chain.skip');
INSERT INTO audit_action (code) VALUES ('pipeline.chain.fail');
