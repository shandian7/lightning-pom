-- V17: whether this machine has ever advertised the running-commands report.
--
-- The mirror in command_running is written only by the instance that holds the session, and only for a
-- session that advertised the capability. So an empty list has two meanings that the read face could not
-- tell apart: the machine is idle, or the machine never promised a report at all. The controller's own
-- javadoc said so out loud rather than guessing.
--
-- The fact belongs to the machine, not to the session: it survives a reconnect and it has to be readable
-- by an instance that does not hold the socket. That is why it is a column here and not a field on the
-- in-memory session, and why it is monotonic - a machine that advertised the report once is capable of it,
-- and a later session that stays silent does not un-capability it.
--
-- Deliberately not a field on AgentRecord: the roster entry is what an operator enrolled, while this is
-- what a session promised. Keeping it a narrow update beside markSeen/markRevoked leaves the record - and
-- the twenty-eight places that construct it - alone.

ALTER TABLE agent ADD COLUMN running_commands_advertised INTEGER NOT NULL DEFAULT 0;