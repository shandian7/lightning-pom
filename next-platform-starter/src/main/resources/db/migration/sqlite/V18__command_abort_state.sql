-- V18: a filed stop instruction keeps what became of it.
--
-- Before this, a row disappeared both when a heartbeat delivered it and when it aged out, so the read face
-- answered the same "not pending" for a stop that landed and a stop that quietly expired. An operator who
-- asked again could not tell whether the machine had been told. The row now carries its state, and terminal
-- rows are kept for the same one-day window before the collector takes them - evidence for a day, not forever.
--
-- SQLite has no ALTER TABLE ADD CONSTRAINT, so the table is rebuilt under the name it has always had, the
-- same shape V16 used for audit_event. The index that drops with the old table is re-created below: a rebuild
-- that forgot it would leave the age scan silent and slow, which is the failure V11 records.
--
-- Existing rows are pending by definition - a delivered or expired row was deleted under the old rule - so
-- they are copied as PENDING with state_at equal to their filing time, which is what the collector compares.
--
-- The CHECK is one line on purpose: BoundedColumnInventoryTest reads constraints line by line, and a clause
-- wrapped across lines would be a constraint the account silently stops seeing.

ALTER TABLE command_abort RENAME TO command_abort_pre_v18;

CREATE TABLE command_abort (
    command_id VARCHAR(64) NOT NULL,
    tenant_id VARCHAR(36) NOT NULL,
    agent_id VARCHAR(36) NOT NULL,
    reason VARCHAR(512) NOT NULL,
    requested_at_epoch_millis BIGINT NOT NULL,
    state VARCHAR(16) NOT NULL DEFAULT 'PENDING',
    state_at_epoch_millis BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (command_id),
    CONSTRAINT ck_command_abort_state CHECK (state IN ('PENDING', 'DELIVERED', 'EXPIRED'))
);

INSERT INTO command_abort (command_id, tenant_id, agent_id, reason, requested_at_epoch_millis, state,
                           state_at_epoch_millis)
SELECT command_id, tenant_id, agent_id, reason, requested_at_epoch_millis, 'PENDING', requested_at_epoch_millis
FROM command_abort_pre_v18;

DROP TABLE command_abort_pre_v18;

CREATE INDEX idx_command_abort_age ON command_abort (requested_at_epoch_millis);