-- V18: PostgreSQL twin of the monitoring items, their check history and the notifications they produced. A monitor item is its own
-- object rather than a rule type: it has a target, a recurring schedule and a history that outlives any one
-- alert. The state columns on the item are the transition memory the notifier reads; the check table keeps
-- one row per execution for the history and trend views.
CREATE TABLE monitor_item (
    tenant_id varchar(36) NOT NULL,
    id varchar(36) NOT NULL,
    name varchar(128) NOT NULL,
    kind varchar(24) NOT NULL,
    target varchar(512) NOT NULL,
    metric varchar(16) NULL,
    threshold integer NULL,
    interval_minutes integer NOT NULL,
    enabled boolean NOT NULL,
    status varchar(16) NOT NULL,
    last_checked_at_epoch_millis bigint NULL,
    last_detail varchar(500) NULL,
    last_notified_at_epoch_millis bigint NULL,
    next_check_at_epoch_millis bigint NOT NULL,
    repeat_minutes integer NOT NULL,
    created_by varchar(64) NOT NULL,
    created_at_epoch_millis bigint NOT NULL,
    updated_by varchar(64) NOT NULL,
    updated_at_epoch_millis bigint NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_monitor_item_kind CHECK (kind IN ('HTTP', 'SSL', 'PORT', 'NODE_THRESHOLD', 'SERVICE_STATUS')),
    CONSTRAINT ck_monitor_item_status CHECK (status IN ('UNKNOWN', 'UP', 'DOWN')),
    CONSTRAINT ck_monitor_item_interval CHECK (interval_minutes >= 1 AND interval_minutes <= 1440),
    CONSTRAINT ck_monitor_item_repeat CHECK (repeat_minutes >= 5 AND repeat_minutes <= 1440)
);

CREATE UNIQUE INDEX uq_monitor_item_name ON monitor_item (tenant_id, name);
CREATE INDEX idx_monitor_item_due ON monitor_item (enabled, next_check_at_epoch_millis);

CREATE TABLE monitor_item_channel (
    tenant_id varchar(36) NOT NULL,
    item_id varchar(36) NOT NULL,
    channel_id varchar(36) NOT NULL,
    PRIMARY KEY (item_id, channel_id),
    CONSTRAINT fk_monitor_item_channel_item FOREIGN KEY (tenant_id, item_id) REFERENCES monitor_item (tenant_id, id) ON DELETE CASCADE,
    CONSTRAINT fk_monitor_item_channel_channel FOREIGN KEY (tenant_id, channel_id) REFERENCES alert_channel (tenant_id, id)
);

CREATE INDEX idx_monitor_item_channel_channel ON monitor_item_channel (tenant_id, channel_id);

CREATE TABLE monitor_check (
    tenant_id varchar(36) NOT NULL,
    id varchar(36) NOT NULL,
    item_id varchar(36) NOT NULL,
    checked_at_epoch_millis bigint NOT NULL,
    status varchar(16) NOT NULL,
    value double precision NULL,
    message varchar(500) NULL,
    duration_millis integer NOT NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_monitor_check_status CHECK (status IN ('UP', 'DOWN')),
    CONSTRAINT fk_monitor_check_item FOREIGN KEY (tenant_id, item_id) REFERENCES monitor_item (tenant_id, id) ON DELETE CASCADE
);

CREATE INDEX idx_monitor_check_item_time ON monitor_check (tenant_id, item_id, checked_at_epoch_millis);
CREATE INDEX idx_monitor_check_prune ON monitor_check (checked_at_epoch_millis);

CREATE TABLE monitor_notification (
    tenant_id varchar(36) NOT NULL,
    id varchar(36) NOT NULL,
    item_id varchar(36) NOT NULL,
    channel_id varchar(36) NOT NULL,
    kind varchar(16) NOT NULL,
    status varchar(16) NOT NULL,
    attempts integer NOT NULL,
    last_error varchar(400) NULL,
    created_at_epoch_millis bigint NOT NULL,
    sent_at_epoch_millis bigint NULL,
    PRIMARY KEY (tenant_id, id),
    CONSTRAINT ck_monitor_notification_kind CHECK (kind IN ('DOWN', 'RECOVERY')),
    CONSTRAINT ck_monitor_notification_status CHECK (status IN ('PENDING', 'SENT', 'DEAD')),
    CONSTRAINT ck_monitor_notification_attempts CHECK (attempts >= 0),
    CONSTRAINT fk_monitor_notification_item FOREIGN KEY (tenant_id, item_id) REFERENCES monitor_item (tenant_id, id) ON DELETE CASCADE
);

CREATE INDEX idx_monitor_notification_due ON monitor_notification (status, created_at_epoch_millis);
CREATE INDEX idx_monitor_notification_item ON monitor_notification (tenant_id, item_id);

INSERT INTO audit_action (code) VALUES ('alert.monitor.create');
INSERT INTO audit_action (code) VALUES ('alert.monitor.update');
INSERT INTO audit_action (code) VALUES ('alert.monitor.delete');
