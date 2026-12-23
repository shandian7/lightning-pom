-- V159: a terminal ticket names a live asset.
--
-- Issuing a ticket already proves the asset exists, and deleting one now clears its tickets in the same
-- transaction, but the table itself never said so: a row could outlive the asset it named (or be written by
-- a future path that forgot the cleanup) until its own expiry. The key makes the reference a database fact
-- and lets a delete cascade instead of depending on every caller remembering.
--
-- SQLite checks a declared key only on a connection that set PRAGMA foreign_keys=ON, and that pragma is per
-- connection, so the triggers below are the part every connection gets: an insert or re-point must name a
-- live asset, and deleting the asset clears its tickets the way the key would. Rows that already named a
-- missing asset are dropped by the copy; the handshake refuses those anyway.

CREATE TABLE terminal_ticket_next (
    token_digest VARCHAR(64) NOT NULL,
    tenant_id VARCHAR(36) NOT NULL,
    user_id VARCHAR(64) NOT NULL,
    asset_id VARCHAR(36) NOT NULL,
    expires_at_epoch_millis BIGINT NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    session_digest VARCHAR(64),
    PRIMARY KEY (token_digest),
    CONSTRAINT fk_terminal_ticket_asset FOREIGN KEY (tenant_id, asset_id)
        REFERENCES asset (tenant_id, id) ON DELETE CASCADE
);

INSERT INTO terminal_ticket_next (
    token_digest, tenant_id, user_id, asset_id, expires_at_epoch_millis, created_at_epoch_millis,
    session_digest)
SELECT
    t.token_digest, t.tenant_id, t.user_id, t.asset_id, t.expires_at_epoch_millis, t.created_at_epoch_millis,
    t.session_digest
FROM terminal_ticket t
WHERE EXISTS (SELECT 1 FROM asset a WHERE a.tenant_id = t.tenant_id AND a.id = t.asset_id);

DROP TABLE terminal_ticket;

ALTER TABLE terminal_ticket_next RENAME TO terminal_ticket;

CREATE INDEX ix_terminal_ticket_expiry ON terminal_ticket (expires_at_epoch_millis);
CREATE INDEX idx_terminal_ticket_owner
    ON terminal_ticket (tenant_id, user_id, expires_at_epoch_millis);

CREATE TRIGGER trg_terminal_ticket_asset_insert BEFORE INSERT ON terminal_ticket
WHEN NOT EXISTS (
    SELECT 1 FROM asset WHERE asset.tenant_id = NEW.tenant_id AND asset.id = NEW.asset_id)
BEGIN
    SELECT RAISE(ABORT, 'terminal_ticket names an asset that does not exist');
END;

CREATE TRIGGER trg_terminal_ticket_asset_update BEFORE UPDATE OF tenant_id, asset_id ON terminal_ticket
WHEN NOT EXISTS (
    SELECT 1 FROM asset WHERE asset.tenant_id = NEW.tenant_id AND asset.id = NEW.asset_id)
BEGIN
    SELECT RAISE(ABORT, 'terminal_ticket names an asset that does not exist');
END;

CREATE TRIGGER trg_asset_terminal_ticket_delete AFTER DELETE ON asset
BEGIN
    DELETE FROM terminal_ticket WHERE tenant_id = OLD.tenant_id AND asset_id = OLD.id;
END;
