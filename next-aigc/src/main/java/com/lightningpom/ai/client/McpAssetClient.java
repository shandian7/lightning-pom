package com.lightningpom.ai.client;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.security.Principal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * The asset-operations capabilities the MCP tools expose on that service's behalf.
 *
 * <p>An MCP tool's answer is JSON, and the data behind it now belongs to another service. The answer is
 * therefore that service's JSON: this port carries the payload across the boundary rather than a domain
 * model, which is what keeps the tool surface independent of how the other service stores its rows.
 *
 * <p>The caller's {@link Principal} travels with every call, because the owning service is the one that
 * authorizes the read or the write.
 */
public interface McpAssetClient {

    /** One asset by id. */
    Map<String, Object> getAsset(Principal caller, UUID assetId);

    /** One page of the tenant's scripts. */
    Map<String, Object> listScripts(Principal caller, String query, PageRequest page);

    /** One script by id. */
    Map<String, Object> getScript(Principal caller, UUID scriptId);

    /** One page of the tenant's service definitions. */
    Map<String, Object> listServices(Principal caller, TenantId tenant, PageRequest page);

    /** The tail of one service's log. */
    Map<String, Object> readServiceLogs(Principal caller, TenantId tenant, UUID serviceId, int tailLines);

    /** Starts one service. */
    void startService(Principal caller, TenantId tenant, UUID serviceId, Instant now);

    /** Stops one service. */
    void stopService(Principal caller, TenantId tenant, UUID serviceId, Instant now);

    /** Restarts one service. */
    void restartService(Principal caller, TenantId tenant, UUID serviceId, Instant now);

    /** Removes one service; the name has to be repeated to confirm. */
    void deleteService(Principal caller, TenantId tenant, UUID serviceId, String confirmName, Instant now);
}
