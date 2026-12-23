-- V156: the single-use memory for MCP confirmation tokens. A signed token is verifiable by anyone who holds
-- it until it expires; this row is what makes the second presentation fail. Keyed by the token's own random id,
-- which the signed payload already binds to the tenant, client, tool and arguments.

CREATE TABLE mcp_confirmation (
    jti VARCHAR(36) NOT NULL,
    expires_at_epoch_millis BIGINT NOT NULL,
    PRIMARY KEY (jti)
) ENGINE = InnoDB;
