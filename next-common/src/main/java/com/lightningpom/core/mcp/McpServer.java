package com.lightningpom.core.mcp;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import java.time.Instant;
import java.util.UUID;

/** A tenant-owned remote MCP server. Header plaintext never lives in this record. */
public record McpServer(
        TenantId tenant,
        UUID id,
        String name,
        String description,
        String transport,
        String url,
        SealedSecret headersSecret,
        Integer headersKeyVersion,
        boolean enabled,
        int requestTimeoutMillis,
        String createdBy,
        Instant createdAt,
        String updatedBy,
        Instant updatedAt) {

    public static final String STREAMABLE = "STREAMABLE";
}
