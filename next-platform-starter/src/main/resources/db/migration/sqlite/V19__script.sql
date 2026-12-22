-- V19: the script library (roadmap M3, design in docs/T190-script-templates.md).
--
-- The body lives here rather than on the machines, which is the decision D1: a script the control plane
-- cannot read is a script it cannot audit, version or reuse across a fleet. The old platform stored the
-- body on the node and kept only a path here; that shape is deliberately not copied.
--
-- Deliberately no nodeIds column: the machines a script runs on are an argument of the run, not a property
-- of the script. Binding them to the row is what made changing a target an edit of the script itself.
--
-- name is unique per tenant, the same handle rule the asset registry uses. body is TEXT with its ceiling
-- enforced in Script's constructor before the write, because MySQL's STRICT_TRANS_TABLES refuses an
-- over-long value where SQLite accepts it.

CREATE TABLE script (
    tenant_id VARCHAR(36) NOT NULL,
    id VARCHAR(36) NOT NULL,
    name VARCHAR(64) NOT NULL,
    description VARCHAR(512) NOT NULL,
    body TEXT NOT NULL,
    default_args VARCHAR(512) NOT NULL,
    created_at_epoch_millis BIGINT NOT NULL,
    created_by VARCHAR(64) NOT NULL,
    updated_at_epoch_millis BIGINT NOT NULL,
    updated_by VARCHAR(64) NOT NULL,
    PRIMARY KEY (tenant_id, id)
);

CREATE UNIQUE INDEX uq_script_name ON script (tenant_id, name);
