-- V5: the build hook's delivery ledger (the five-minute replay window). See the MySQL V157 twin for the
-- reasoning; the baseline stays byte-for-byte as released, so this arrives as an increment.

CREATE TABLE build_hook_request (
  tenant_id varchar(36) NOT NULL,
  config_id varchar(36) NOT NULL,
  idempotency_key varchar(128) NOT NULL,
  timestamp_epoch_millis bigint NOT NULL,
  body_sha256 varchar(64) NOT NULL,
  created_at_epoch_millis bigint NOT NULL,
  PRIMARY KEY (tenant_id, config_id, idempotency_key),
  CONSTRAINT fk_build_hook_request_hook FOREIGN KEY (tenant_id, config_id)
    REFERENCES build_hook (tenant_id, config_id) ON DELETE CASCADE,
  CONSTRAINT ck_build_hook_request_hash CHECK (length(body_sha256) = 64)
);

CREATE INDEX idx_build_hook_request_created ON build_hook_request (created_at_epoch_millis);
