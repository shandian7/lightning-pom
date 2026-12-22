-- V15: PostgreSQL twin of the saga ledger migration.
CREATE TABLE saga_step (
    saga_id varchar(36) NOT NULL,
    step integer NOT NULL,
    operation varchar(128) NOT NULL,
    state varchar(32) NOT NULL,
    at_epoch_millis bigint NOT NULL,
    PRIMARY KEY (saga_id, step)
);
CREATE INDEX idx_saga_step_saga ON saga_step (saga_id, step);
