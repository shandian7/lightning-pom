package com.lightningpom.ai.client;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.security.Principal;
import java.util.Map;

/**
 * The pipeline-build catalog, as the MCP tools expose it: the tenant's pipeline definitions.
 */
public interface McpPipelineCatalogClient {

    /** One page of the tenant's pipeline definitions. */
    Map<String, Object> listPipelines(Principal caller, TenantId tenant, PageRequest page);
}
