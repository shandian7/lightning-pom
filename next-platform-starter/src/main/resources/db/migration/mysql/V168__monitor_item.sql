-- V168: MySQL twin of the monitoring item migration.
CREATE TABLE monitor_item (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    name VARCHAR(128) NOT NULL COLLATE utf8mb4_bin,
    kind VARCHAR(24) NOT NULL COLLATE utf8mb4_bin,
    target VARCHAR(512) NOT NULL,
    metric VARCHAR(16) NULL COLLATE utf8mb4_bin,
    threshold INTEGER NULL,
    interval_minutes INTEGER NOT NULL,
    enabled BOOLEAN NOT NULL,
    status VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    last_checked_at_epoch_millis BIGINT NULL,
    last_detail VARCHAR(500) NULL,
    last_notified_at_epoch_millis BIGINT NULL,
    next_check_at_epoch_millis BIGINT NOT NULL,
    repeat_minutes INTEGER NOT NULL,
    created_by VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    created_at_epoch_millis BIGINT NOT NULL,
    updated_by VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_monitor_item_kind CHECK (kind IN ('HTTP', 'SSL', 'PORT', 'NODE_THRESHOLD', 'SERVICE_STATUS')),
    CONSTRAINT ck_monitor_item_status CHECK (status IN ('UNKNOWN', 'UP', 'DOWN')),
    CONSTRAINT ck_monitor_item_interval CHECK (interval_minutes >= 1 AND interval_minutes <= 1440),
    CONSTRAINT ck_monitor_item_repeat CHECK (repeat_minutes >= 5 AND repeat_minutes <= 1440)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_bin;

CREATE UNIQUE INDEX uq_monitor_item_name ON monitor_item (tenant_id, name);
CREATE INDEX idx_monitor_item_due ON monitor_item (enabled, next_check_at_epoch_millis);

CREATE TABLE monitor_item_channel (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    item_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    channel_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    PRIMARY KEY (item_id, channel_id),
    CONSTRAINT fk_monitor_item_channel_item FOREIGN KEY (tenant_id, item_id) REFERENCES monitor_item (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_monitor_item_channel_channel FOREIGN KEY (tenant_id, channel_id) REFERENCES alert_channel (tenant_id, id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_bin;

CREATE INDEX idx_monitor_item_channel_channel ON monitor_item_channel (tenant_id, channel_id);

CREATE TABLE monitor_check (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    item_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    checked_at_epoch_millis BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    value DOUBLE NULL,
    message VARCHAR(500) NULL,
    duration_millis INTEGER NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_monitor_check_status CHECK (status IN ('UP', 'DOWN')),
    CONSTRAINT fk_monitor_check_item FOREIGN KEY (tenant_id, item_id) REFERENCES monitor_item (tenant_id, id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_bin;

CREATE INDEX idx_monitor_check_item_time ON monitor_check (tenant_id, item_id, checked_at_epoch_millis);
CREATE INDEX idx_monitor_check_prune ON monitor_check (checked_at_epoch_millis);

CREATE TABLE monitor_notification (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    item_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    channel_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    kind VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    status VARCHAR(16) NOT NULL COLLATE utf8mb4_bin,
    attempts INTEGER NOT NULL,
    last_error VARCHAR(400) NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    sent_at_epoch_millis BIGINT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_monitor_notification_kind CHECK (kind IN ('DOWN', 'RECOVERY')),
    CONSTRAINT ck_monitor_notification_status CHECK (status IN ('PENDING', 'SENT', 'DEAD')),
    CONSTRAINT ck_monitor_notification_attempts CHECK (attempts >= 0),
    CONSTRAINT fk_monitor_notification_item FOREIGN KEY (tenant_id, item_id) REFERENCES monitor_item (tenant_id, id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_bin;

CREATE INDEX idx_monitor_notification_due ON monitor_notification (status, created_at_epoch_millis);
CREATE INDEX idx_monitor_notification_item ON monitor_notification (tenant_id, item_id);

INSERT INTO audit_action (code) VALUES ('alert.monitor.create');
INSERT INTO audit_action (code) VALUES ('alert.monitor.update');
INSERT INTO audit_action (code) VALUES ('alert.monitor.delete');
