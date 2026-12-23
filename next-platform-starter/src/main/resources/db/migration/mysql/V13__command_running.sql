-- V13: what each machine said it is running, mirrored so any instance can read it.
--
-- The heartbeat's running-command list arrives at whichever instance holds the socket. T104 made that
-- report the key to delivering an abort, but the report itself stayed in that instance's memory - so an
-- operator on a second instance could neither see a running command nor learn the id needed to stop it.
-- This table is the mirror that closes that gap: it says "this machine reported these ids, and this is
-- the beat that said it", and nothing more.
--
-- It is deliberately not a command ledger. There is no state column, no terminal row and no argv: the
-- row exists only while the machine keeps saying the command is running, and an operator's question -
-- "what is on that box right now, and what id do I name to stop it" - needs exactly these columns.
-- Anything beyond them is a lifecycle claim nobody writes, which is the shape T103 declined to build.
--
-- The primary key is (tenant_id, command_id), unlike file_transfer's bare transfer_id: ids here are
-- overwritten by the machine's own report every beat, so a second tenant must not be able to collide
-- onto one row at all, and naming the tenant in the key is cheaper than refusing the collision.

CREATE TABLE command_running (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    command_id VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    agent_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    first_reported_at_epoch_millis BIGINT NOT NULL,
    reported_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (tenant_id, command_id)
) ENGINE = InnoDB;

CREATE INDEX idx_command_running_agent ON command_running (tenant_id, agent_id, reported_at_epoch_millis);
CREATE INDEX idx_command_running_age ON command_running (reported_at_epoch_millis);