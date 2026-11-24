-- V12: an abort instruction that has to survive the instance that received it.
--
-- Same mechanism as V7's cancel column, one difference: a transfer has a row whose ownership and state can
-- be checked before an instruction is accepted, and a command has none. This table therefore holds decisions
-- only. It cannot answer "no such command" or "it already finished"; the driver consuming a row and sending
-- the frame is the only evidence of delivery.
--
-- Deliberately not a command ledger: "what is running on that machine" is already answered per machine by the
-- heartbeat's running-command report. Rows are collected by age, because an instruction for a command that
-- ended without anybody consuming it would otherwise claim forever that something is being asked to stop.
--
-- command_id is the primary key on its own, so one id names one row for the whole deployment and a second
-- tenant filing the same id is a collision the port refuses rather than a rewrite of somebody else's decision.

CREATE TABLE command_abort (
    command_id VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    agent_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    reason VARCHAR(512) NOT NULL,
    requested_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (command_id)
) ENGINE = InnoDB;

CREATE INDEX idx_command_abort_age ON command_abort (requested_at_epoch_millis);