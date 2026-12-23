-- V87: T274 -- release cancellation. MySQL widens the two status CHECKs in place (8.0.16+ DROP CHECK),
-- adds the batch's cancel flag with V85's exact spelling, and seeds the one new audit verb.
ALTER TABLE build_release DROP CHECK ck_build_release_status;
ALTER TABLE build_release ADD CONSTRAINT ck_build_release_status CHECK (status IN ('RUNNING', 'SUCCEEDED', 'FAILED', 'CANCELLED'));

ALTER TABLE build_release_batch DROP CHECK ck_build_release_batch_status;
ALTER TABLE build_release_batch ADD CONSTRAINT ck_build_release_batch_status CHECK (status IN ('RUNNING', 'SUCCEEDED', 'PARTIAL', 'FAILED', 'CANCELLED'));
ALTER TABLE build_release_batch ADD COLUMN cancel_requested BOOLEAN NOT NULL DEFAULT FALSE;

INSERT INTO audit_action (code) VALUES ('build.release.cancel');
