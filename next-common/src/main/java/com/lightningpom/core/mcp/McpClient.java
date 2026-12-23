package com.lightningpom.core.mcp;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.security.Role;
import java.time.Instant;
import java.util.UUID;

/**
 * One registered MCP client. The plaintext token leaves the process exactly once, at registration; the row keeps
 * a hash for constant-time comparison and a sealed copy for the management page's connectivity check.
 */
public record McpClient(
        TenantId tenant,
        UUID id,
        String clientId,
        String name,
        Role role,
        String tokenPrefix,
        String tokenSha256,
        SealedSecret tokenSecret,
        String createdBy,
        Instant createdAt,
        Instant revokedAt,
        Instant lastUsedAt) {

    public boolean active() {
        return revokedAt == null;
    }
}
