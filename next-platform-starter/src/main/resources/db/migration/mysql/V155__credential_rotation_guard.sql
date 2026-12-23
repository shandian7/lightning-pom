-- V155: one global row serialises credential rotations, so two concurrent rotate calls cannot both pass the
-- expected-version check and re-seal every row twice. The UPDATE that takes this lock lives in the store and
-- runs inside the rotation's unit of work; the value is never read.

CREATE TABLE credential_rotation_guard (
    id BIGINT NOT NULL,
    version BIGINT NOT NULL,
    PRIMARY KEY (id)
) ENGINE = InnoDB;

INSERT INTO credential_rotation_guard (id, version) VALUES (1, 0);
