package com.lightningpom.ai.core.mcp;

import com.lightningpom.core.TenantId;
import java.util.UUID;

/** Which discovered tool this is: tenant, server, tool id and name. */
public record McpToolIdentity(TenantId tenant, UUID serverId, UUID id, String name) {}
