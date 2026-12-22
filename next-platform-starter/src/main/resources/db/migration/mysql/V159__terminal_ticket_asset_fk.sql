-- V159: a terminal ticket names a live asset.
--
-- Issuing a ticket already proves the asset exists, and deleting one now clears its tickets in the same
-- transaction, but the table itself never said so: a row could outlive the asset it named (or be written by
-- a future path that forgot the cleanup) until its own expiry. The key makes the reference a database fact
-- and lets a delete cascade instead of depending on every caller remembering.
--
-- Rows seeded before this migration may already name a deleted asset; they are removed first so the key can
-- be added. A ticket that names a missing asset can never be consumed (the handshake re-checks existence),
-- so nothing reachable is lost.

DELETE FROM terminal_ticket
WHERE NOT EXISTS (
    SELECT 1 FROM asset
    WHERE asset.tenant_id = terminal_ticket.tenant_id AND asset.id = terminal_ticket.asset_id);

ALTER TABLE terminal_ticket
    ADD CONSTRAINT fk_terminal_ticket_asset FOREIGN KEY (tenant_id, asset_id)
        REFERENCES asset (tenant_id, id) ON DELETE CASCADE;

CREATE INDEX idx_terminal_ticket_owner
    ON terminal_ticket (tenant_id, user_id, expires_at_epoch_millis);
