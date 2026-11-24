-- V42: the asset and script registries compared a millisecond timestamp to decide who won an edit.
--
-- Both adapters keep the snapshot a caller read in the WHERE of their update, so that the second of two
-- operators editing one row is refused instead of silently overwriting the first. A timestamp is a version
-- token only as long as a successful write always changes it, and it does not: two operators can read one
-- row and both write inside the same millisecond, which stores the very value the second writer is still
-- comparing against. That second update then matches, and the first edit is lost with no error anywhere.
--
-- revision is the per-row counter that closes that gap. Every successful update bumps it, the adapters read
-- it beside the timestamp they were given and name it in the same WHERE, and two writes founded on one read
-- can no longer both land however close together they are.
--
-- Storage-only on purpose: the domain records and the AssetStore/ScriptStore signatures do not carry it, no
-- SELECT lists the column for a reader, and it never leaves the adapter. Existing rows start at 0 through the
-- DEFAULT, so no backfill and no application change is needed beyond the stores' own statements. The same two
-- statements are in both dialect directories, so the schema-parity scan compares equal shapes file by file.
ALTER TABLE asset ADD COLUMN revision BIGINT NOT NULL DEFAULT 0;
ALTER TABLE script ADD COLUMN revision BIGINT NOT NULL DEFAULT 0;
