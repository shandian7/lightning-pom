-- V40: the operator session behind a terminal ticket (T215).
--
-- A PTY outlives the HTTP request that opened it, and its WebSocket carries a ticket rather than a cookie. Without
-- the session digest the only rule the open socket could check was its own one-time use, so evicting the session
-- left the shell alive for the terminal's four-hour maximum. Nullable because rows issued before this column
-- existed have no digest; a null means "unknown", which skips the check rather than pretending it passed.

ALTER TABLE terminal_ticket ADD COLUMN session_digest VARCHAR(64) NULL;
