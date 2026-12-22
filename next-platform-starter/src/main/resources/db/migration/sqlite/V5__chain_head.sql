-- V5: one head row per tenant for the audit chain.
--
-- Sequence numbers used to be allocated by reading the last audit_event row and inserting after it.
-- SQLite serialises writers anyway, but the two deliveries have to agree on the schema, and the
-- allocator is the same statement in both.

CREATE TABLE chain_head (
    tenant_id VARCHAR(36) NOT NULL,
    seq BIGINT NOT NULL,
    last_hash VARCHAR(64) NOT NULL,
    PRIMARY KEY (tenant_id)
);

-- Existing chains have to carry their real head, or the next append would fork the history.
INSERT INTO chain_head (tenant_id, seq, last_hash)
SELECT head.tenant_id, head.seq, head.hash
FROM audit_event head
JOIN (SELECT tenant_id, MAX(seq) AS max_seq FROM audit_event GROUP BY tenant_id) latest
    ON latest.tenant_id = head.tenant_id AND latest.max_seq = head.seq;
