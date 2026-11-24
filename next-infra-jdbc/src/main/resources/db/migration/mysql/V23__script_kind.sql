-- V23: the same column and the same CHECK as the SQLite file (T194).
--
-- SHELL keeps every existing row's meaning: a POSIX shell program. ARGV stores one argument per line and is
-- dispatched as a vector without a shell. The engine-level CHECK keeps a kind Java cannot read out of the
-- table, and BoundedColumnInventoryTest compares the width with the ScriptKind enum.

ALTER TABLE script ADD COLUMN kind VARCHAR(16) NOT NULL DEFAULT 'SHELL' AFTER body;

ALTER TABLE script ADD CONSTRAINT ck_script_kind CHECK (kind IN ('SHELL', 'ARGV'));
