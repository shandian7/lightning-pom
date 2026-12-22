-- V163: the audit chain is per service, not one global order per tenant.
--
-- See the PostgreSQL V13 twin for the reasoning. Existing rows were written by the pre-split control
-- plane and are backfilled with the reserved marker 'control-plane'; their sequence numbers and hash
-- links are left untouched so a pre-split chain still verifies. The marker is the compatibility
-- switch in AuditChain, and no live service uses it.

ALTER TABLE chain_head ADD COLUMN service VARCHAR(64) NOT NULL DEFAULT 'control-plane' COLLATE utf8mb4_bin;
ALTER TABLE chain_head DROP PRIMARY KEY, ADD PRIMARY KEY (service, tenant_id);

ALTER TABLE audit_event ADD COLUMN service VARCHAR(64) NOT NULL DEFAULT 'control-plane' COLLATE utf8mb4_bin;
ALTER TABLE audit_event DROP PRIMARY KEY, ADD PRIMARY KEY (service, tenant_id, seq);
