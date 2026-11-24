-- V19: the same decision as the SQLite file - the script library lives in the control plane.
--
-- The body lives here rather than on the machines, which is the decision D1: a script the control plane
-- cannot read is a script it cannot audit, version or reuse across a fleet. The old platform stored the
-- body on the node and kept only a path here; that shape is deliberately not copied.
--
-- Deliberately no nodeIds column: the machines a script runs on are an argument of the run, not a property
-- of the script. Binding them to the row is what made changing a target an edit of the script itself.
--
-- name is unique per tenant, the same handle rule the asset registry uses. The collation matches V14's:
-- names and ids are compared as literals, and a case-insensitive collation would let two scripts differ
-- only by case. body's ceiling is enforced in Script's constructor before the write, because this engine
-- runs STRICT_TRANS_TABLES and refuses an over-long value where SQLite accepts it.

CREATE TABLE script (
    tenant_id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    id VARCHAR(36) NOT NULL COLLATE utf8mb4_bin,
    name VARCHAR(64) NOT NULL COLLATE utf8mb4_bin,
    description VARCHAR(512) NOT NULL,
    body TEXT NOT NULL,
    default_args VARCHAR(512) NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    created_by VARCHAR(64) NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    updated_by VARCHAR(64) NOT NULL,
    PRIMARY KEY (tenant_id, id)
) ENGINE = InnoDB;

CREATE UNIQUE INDEX uq_script_name ON script (tenant_id, name);
