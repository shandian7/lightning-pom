-- V157: the build hook's delivery ledger (the five-minute replay window). See the MySQL twin for the
-- reasoning; the schema is the same apart from the dialect spellings.

CREATE TABLE build_hook_request (
    tenant_id VARCHAR(36) NOT NULL,
    config_id VARCHAR(36) NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    timestamp_epoch_millis BIGINT NOT NULL,
    body_sha256 VARCHAR(64) NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, config_id, idempotency_key),
    CONSTRAINT fk_build_hook_request_hook FOREIGN KEY (tenant_id, config_id)
        REFERENCES build_hook (tenant_id, config_id) ON DELETE CASCADE,
    CONSTRAINT ck_build_hook_request_hash CHECK (length(body_sha256) = 64)
);

CREATE INDEX idx_build_hook_request_created ON build_hook_request (created_at_epoch_millis);
