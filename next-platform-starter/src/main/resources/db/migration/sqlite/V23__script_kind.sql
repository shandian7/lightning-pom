-- V23: a script says how its body is read (T194).
--
-- SHELL is the shape every existing row has: a POSIX shell program handed to sh -c after expansion.
-- ARGV is a command vector: the body carries one argument per line, and dispatch decodes it into argv
-- without a shell. The default is the old shape, so an upgrade needs no backfill and an old client that
-- never sends a kind keeps working.
--
-- The CHECK is here for the same reason script_run.status has one: a row this platform cannot read must be
-- refused by the engine, not discovered later as a 400 on a route. The column is also registered in
-- BoundedColumnInventoryTest, which compares the width with the ScriptKind enum.

ALTER TABLE script ADD COLUMN kind VARCHAR(16) NOT NULL DEFAULT 'SHELL'
    CHECK (kind IN ('SHELL', 'ARGV'));
