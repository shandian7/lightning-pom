package com.lightningpom.core.mcp;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;

/** Seals/opens the complete header JSON with tenant/server-bound associated data. */
public interface McpServerSecretCipher {

    SealedSecret seal(TenantId tenant, String serverId, String headerJson);

    String open(TenantId tenant, String serverId, SealedSecret secret);
}
