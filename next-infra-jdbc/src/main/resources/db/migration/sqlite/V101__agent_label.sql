-- V101: machine labels (M15-8), the same table as MySQL. No foreign key: an agent row is never deleted,
-- and a label must not make revocation fail.
CREATE TABLE agent_label (
    tenant_id VARCHAR(36) NOT NULL,
    agent_id VARCHAR(36) NOT NULL,
    label_key VARCHAR(64) NOT NULL,
    label_value VARCHAR(256) NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, agent_id, label_key)
);

CREATE INDEX idx_agent_label_value ON agent_label (tenant_id, label_key, label_value);
