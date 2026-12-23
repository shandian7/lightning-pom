-- V112: one global row serialises platform-adminmin grants and revokes, so the last-admin check and delete
-- cannot be separated by another instance's commit.

CREATE TABLE platform_admin_guard (
    id BIGINT NOT NULL,
    version BIGINT NOT NULL,
    PRIMARY KEY (id)
) ENGINE = InnoDB;

INSERT INTO platform_admin_guard (id, version) VALUES (1, 0);
