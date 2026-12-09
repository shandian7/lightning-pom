-- V9: a terminal ticket names a live asset (the SQLite/MySQL V159 slice).

DELETE FROM terminal_ticket
WHERE NOT EXISTS (
    SELECT 1 FROM asset
    WHERE asset.tenant_id = terminal_ticket.tenant_id AND asset.id = terminal_ticket.asset_id);

ALTER TABLE terminal_ticket
    ADD CONSTRAINT fk_terminal_ticket_asset FOREIGN KEY (tenant_id, asset_id)
        REFERENCES asset (tenant_id, id) ON DELETE CASCADE;

CREATE INDEX idx_terminal_ticket_owner
    ON terminal_ticket (tenant_id, user_id, expires_at_epoch_millis);
