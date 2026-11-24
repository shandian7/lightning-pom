-- V101: machine labels (M15-8).
--
-- Labels are tenant-scoped inventory metadata: a key/value pair per machine, written by OWNER/OPERATOR and
-- read by anyone who may read the fleet. They are not a second name and not a placement constraint; the
-- single-value groupName of the old console is deliberately not revived.

CREATE TABLE agent_label (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    agent_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    label_key VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    label_value VARCHAR(256) NOT NULL COLLATE utf8mb4_bin,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, agent_id, label_key)
) ENGINE = InnoDB;

CREATE INDEX idx_agent_label_value ON agent_label (tenant_id, label_key, label_value);
