-- V6: what the control plane knows about file transfers right now.
--
-- This is operational state, not the record: every transfer's beginning and end is already in audit_event,
-- hashed, forever. This table exists so an operator can ask "is anything moving, and how did the last one
-- end" without walking the chain, and so a cancel can be checked against the tenant that owns the transfer
-- before anybody is told to stop.
--
-- path_digest holds a digest of (root id, relative path) rather than the path itself. The readable route
-- belongs to the audit detail; a second, unhashed copy of customer file names here would be a shadow
-- inventory nobody designed, which is how the old project's tables ended up holding more about its clients
-- than anyone could account for.
--
-- Rows are collected by age, including IN_FLIGHT ones: a driver that died without writing a terminal would
-- otherwise leave this table claiming a transfer is running forever.

CREATE TABLE file_transfer (
    transfer_id VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    agent_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    direction VARCHAR(16) NOT NULL,
    path_digest VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    size_bytes BIGINT NOT NULL,
    sha256 VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    state VARCHAR(16) NOT NULL,
    bytes_transferred BIGINT NOT NULL,
    detail VARCHAR(512) NOT NULL,
    opened_at_epoch_millis BIGINT NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (transfer_id)
) ENGINE = InnoDB;

CREATE INDEX idx_file_transfer_agent ON file_transfer (tenant_id, agent_id, opened_at_epoch_millis);
CREATE INDEX idx_file_transfer_age ON file_transfer (updated_at_epoch_millis);
