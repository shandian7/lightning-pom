-- V13: the audit chain is per service, not one global order per tenant.
--
-- Before this migration every service appended to the same (tenant_id, seq) chain. Two services writing
-- one tenant therefore competed for the same chain_head row and produced a sequence that no single
-- service could verify on its own. The head and the events now carry the writing service, and the
-- primary keys lead with it so each service owns its own chain and its own lock.
--
-- Existing rows were written by the pre-split control plane. They are backfilled with the reserved
-- marker 'control-plane' rather than being renumbered: their sequence numbers and hash links stay
-- exactly as they were, so a chain written before this migration still verifies. That marker is the
-- compatibility switch in AuditChain - rows carrying it are hashed with the pre-split algorithm,
-- rows from any other service are hashed with the service-aware one. No live service uses the marker.
--
-- The default is part of the migration, not a later application concern: it is what backfills the
-- historical rows and a service that writes before its own name is configured still lands in the
-- legacy chain instead of failing the append.

ALTER TABLE chain_head ADD COLUMN service varchar(64) NOT NULL DEFAULT 'control-plane';
ALTER TABLE chain_head DROP CONSTRAINT chain_head_pkey;
ALTER TABLE chain_head ADD PRIMARY KEY (service, tenant_id);

ALTER TABLE audit_event ADD COLUMN service varchar(64) NOT NULL DEFAULT 'control-plane';
ALTER TABLE audit_event DROP CONSTRAINT audit_event_pkey;
ALTER TABLE audit_event ADD PRIMARY KEY (service, tenant_id, seq);
