-- V157: the build hook's delivery ledger (the five-minute replay window).
--
-- A signature proves a delivery was made by someone holding the secret; it does not prove it was made
-- once. The timestamp is inside the signed material and the window bounds how long a captured pair stays
-- valid, but within that window the exact same delivery can be presented again and again - each time
-- starting another build.
--
-- The row here is the claim: (tenant, config, idempotency key) is the primary key, and the key is derived
-- from the delivery itself, so the second presentation of one delivery loses the insert and is refused.
-- The key is the SHA-256 of the config id and the delivery's event key, which is the sender's own event id
-- when it sends one and the signed timestamp plus the body digest when it does not.
--
-- Rows are pruned a little after the signature window closes: past it the same delivery would fail the
-- timestamp check anyway, so the row has nothing left to defend. The pruning is what keeps this table
-- proportional to the hook traffic of one window rather than to all traffic ever.

CREATE TABLE build_hook_request (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    config_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    idempotency_key VARCHAR(128) NOT NULL COLLATE utf8mb4_bin,
    timestamp_epoch_millis BIGINT NOT NULL,
    body_sha256 VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    created_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, config_id, idempotency_key),
    CONSTRAINT fk_build_hook_request_hook FOREIGN KEY (tenant_id, config_id)
        REFERENCES build_hook (tenant_id, config_id) ON DELETE CASCADE,
    CONSTRAINT ck_build_hook_request_hash CHECK (length(body_sha256) = 64)
) ENGINE = InnoDB;

CREATE INDEX idx_build_hook_request_created ON build_hook_request (created_at_epoch_millis);
