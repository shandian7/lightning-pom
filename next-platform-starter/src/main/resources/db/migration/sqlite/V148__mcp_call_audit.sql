-- V148: one audit row per MCP tool call.
--
-- The tool itself is the object an operator filters by; the client id is the actor, so no extra row is needed
-- to name the caller. Expand only: an older reader sees one more verb it can ignore.
INSERT INTO audit_action (code) VALUES ('mcp.call');
