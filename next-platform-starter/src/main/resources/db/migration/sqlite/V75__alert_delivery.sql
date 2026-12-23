-- V75: alert deliveries (M9-4, T255).
--
-- One row per event and channel. Retries move this row's attempt counters; a manual resend resets it and
-- increments resend_count, so one alert never multiplies into a row per attempt. event_id/channel_id carry no
-- FK: deleting a channel must not erase the history of what it was sent, and the worker treats a missing
-- channel as a dead delivery.

CREATE TABLE alert_delivery (
    id VARCHAR(36) NOT NULL,
    tenant_id VARCHAR(36) NOT NULL,
    event_id VARCHAR(36) NULL,
    channel_id VARCHAR(36) NOT NULL,
    kind VARCHAR(16) NOT NULL,
    status VARCHAR(16) NOT NULL,
    attempts INTEGER NOT NULL,
    resend_count INTEGER NOT NULL,
    next_attempt_at_epoch_millis BIGINT NOT NULL,
    last_attempt_at_epoch_millis BIGINT NULL,
    last_error VARCHAR(400) NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT ck_alert_delivery_kind CHECK (kind IN ('ALERT', 'TEST')),
    CONSTRAINT ck_alert_delivery_status CHECK (status IN ('PENDING', 'SENT', 'DEAD')),
    CONSTRAINT ck_alert_delivery_attempts CHECK (attempts >= 0 AND resend_count >= 0)
);

CREATE INDEX idx_alert_delivery_due ON alert_delivery (tenant_id, status, next_attempt_at_epoch_millis);
CREATE INDEX idx_alert_delivery_channel ON alert_delivery (tenant_id, channel_id);
