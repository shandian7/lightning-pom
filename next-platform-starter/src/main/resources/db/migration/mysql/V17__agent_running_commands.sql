-- V17: the same decision as the SQLite file - whether this machine has ever advertised the
-- running-commands report.
--
-- An empty command mirror has two meanings: the machine is idle, or it never promised a report. The
-- capability lives on the in-memory session of whichever instance holds the socket, so a reader on
-- another instance cannot answer which of the two it is. This column is that answer, persisted.
--
-- Monotonic: advertising the report once makes the machine capable of it, and a later silent session does
-- not take that back. Written once per authenticated handshake, not once per heartbeat.
--
-- TINYINT rather than BOOLEAN for the same reason app_user.password_change_required uses it: the two
-- dialects have to agree on what the adapters read back, and the JDBC adapter reads an int.

ALTER TABLE agent ADD COLUMN running_commands_advertised TINYINT NOT NULL DEFAULT 0;