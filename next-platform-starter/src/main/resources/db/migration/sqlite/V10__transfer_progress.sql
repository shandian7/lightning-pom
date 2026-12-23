-- V10: the two questions an in-flight row has been answering with one column.
--
-- `updated_at_epoch_millis` means "when was this row last touched", and the collector ages on exactly that —
-- including the case where an operator files a cancel while the driving instance still has seconds left to
-- write its terminal: V7's instruction must not be swept out from under the thread that has to act on it.
-- The monitoring page read the same column and called a row *stalled* when it stops moving. Those are
-- different facts, and the two-JVM measurement of 2026-11-04 showed the difference is not academic: filing a
-- cancel moved the timestamp, so the abandoned row an operator had just acted on began reporting itself fresh.
--
-- progress_at_epoch_millis is the column the driver moves, and only the driver — bytes reaching the peer are
-- the thing an operator is actually asking about when they ask whether a transfer has stopped. Rows that
-- already exist are backfilled to when they opened: a row that never reported progress last moved when it
-- started, and a literal zero here would claim an epoch nobody transferred in.

ALTER TABLE file_transfer ADD COLUMN progress_at_epoch_millis INTEGER NOT NULL DEFAULT 0;
UPDATE file_transfer SET progress_at_epoch_millis = opened_at_epoch_millis;
