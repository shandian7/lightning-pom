-- V83: offsite backup object key (M11 follow-up, T269).
ALTER TABLE system_backup ADD COLUMN remote_key VARCHAR(512) NULL;
