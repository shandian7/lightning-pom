-- V74: alert states, events and the evaluator lease (M9-3, T254).
--
-- alert_state is current state only; alert_event is the transition log. The lease is both the single-evaluator
-- lock per tenant and the fairness cursor for the next scan.

CREATE TABLE alert_state (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    rule_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    target_key VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    state VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    since_epoch_millis BIGINT NOT NULL,
    ${quote}last_value${quote} VARCHAR(128) NOT NULL COLLATE utf8mb4_bin,
    last_threshold VARCHAR(128) NOT NULL COLLATE utf8mb4_bin,
    data_untrusted BOOLEAN NOT NULL,
    last_evaluated_at_epoch_millis BIGINT NOT NULL,
    last_evaluator VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    consecutive_clean INTEGER NOT NULL,
    PRIMARY KEY (tenant_id, rule_id, target_key),
    CONSTRAINT ck_alert_state_value CHECK (state IN ('OK', 'FIRING')),
    CONSTRAINT ck_alert_state_clean CHECK (consecutive_clean >= 0),
    CONSTRAINT fk_alert_state_rule FOREIGN KEY (tenant_id, rule_id) REFERENCES alert_rule (tenant_id, id) ON DELETE CASCADE
) ENGINE = InnoDB;

CREATE INDEX idx_alert_state_rule ON alert_state (tenant_id, rule_id);

CREATE TABLE alert_event (
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    rule_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    target_key VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    state VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    value VARCHAR(128) NOT NULL COLLATE utf8mb4_bin,
    threshold VARCHAR(128) NOT NULL COLLATE utf8mb4_bin,
    data_untrusted BOOLEAN NOT NULL,
    evaluated_at_epoch_millis BIGINT NOT NULL,
    evaluator_instance VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    PRIMARY KEY (id),
    CONSTRAINT ck_alert_event_state CHECK (state IN ('FIRING', 'RESOLVED')),
    CONSTRAINT fk_alert_event_rule FOREIGN KEY (tenant_id, rule_id) REFERENCES alert_rule (tenant_id, id) ON DELETE CASCADE
) ENGINE = InnoDB;

CREATE INDEX idx_alert_event_tenant_time ON alert_event (tenant_id, evaluated_at_epoch_millis);
CREATE INDEX idx_alert_event_rule_time ON alert_event (tenant_id, rule_id, evaluated_at_epoch_millis);

CREATE TABLE alert_eval_lease (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    owner VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    claimed_until_epoch_millis BIGINT NOT NULL,
    last_evaluated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id)
) ENGINE = InnoDB;
