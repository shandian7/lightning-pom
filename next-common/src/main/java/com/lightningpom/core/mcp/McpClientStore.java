package com.lightningpom.core.mcp;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** Tenant-scoped MCP clients. Revocation is a timestamp, never a delete, so the audit trail keeps its subject. */
public interface McpClientStore {

    PageResult<McpClient> page(TenantId tenant, PageRequest request);

    Optional<McpClient> find(TenantId tenant, UUID id);

    Optional<McpClient> findByClientId(TenantId tenant, String clientId);

    void create(McpClient client);

    boolean revoke(TenantId tenant, UUID id, Instant revokedAt);

    /** Records activity at most once a minute; a no-op update is cheaper than a write per tool call. */
    void touch(TenantId tenant, String clientId, Instant now);
}
