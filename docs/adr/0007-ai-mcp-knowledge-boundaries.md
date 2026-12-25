# 0007: AI, MCP and knowledge-base boundaries

- **Status:** Accepted

## Context

AI chat can call tools, external MCP servers can expose remote tools, and the knowledge
base retrieves tenant content. These paths cross trust boundaries: prompt or tool input
must not become an unexamined write, outbound requests must not reach arbitrary hosts, and
secrets must not enter prompts, tool arguments, logs or audit details.

## Decision

- AI providers are configured in a platform catalogue; tenants choose a model and supply
  credentials that are encrypted at rest. Requests cannot override provider base URLs or
  keys, and outbound model hosts are constrained by an allowlist.
- The built-in MCP server authenticates bearer tokens bound to tenant, client and role.
  Tools are classified as read-only, controlled-write or destructive. Write/destructive
  calls require a preview and a short-lived confirmation token bound to the tool,
  arguments and client.
- External MCP servers use Streamable HTTP with HTTPS-only URLs, validated headers and a
  per-tool review state. Unknown or changed tool definitions are not callable until
  reviewed; write risk remains refused.
- Knowledge-base retrieval uses tenant-scoped datasets and embeddings. Audit records count
  and identifiers, not document bodies, prompts or secrets.

## Consequences

- Adding a tool requires a risk class, authorization checks, confirmation behavior for
  non-read tools and tests for tenant isolation.
- MCP sessions and tokens are revocable; revocation takes effect on the next request.
- Retrieval and chat failures degrade without leaking secrets or fabricating citations.
