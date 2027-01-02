-- V17: allow the Feishu (Lark) bot webhook as a channel provider.
ALTER TABLE alert_channel DROP CONSTRAINT ck_alert_channel_provider;
ALTER TABLE alert_channel ADD CONSTRAINT ck_alert_channel_provider CHECK (provider IS NULL OR provider IN ('GENERIC', 'DINGTALK', 'WECOM', 'FEISHU'));
