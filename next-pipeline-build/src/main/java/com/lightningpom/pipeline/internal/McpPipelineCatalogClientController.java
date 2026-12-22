package com.lightningpom.pipeline.internal;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSummary;
import com.lightningpom.pipeline.core.usecase.ManagePipelinesUseCase;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The pipeline catalog the MCP tools expose.
 *
 * <p>One page of the tenant's pipeline definitions: the list a tool answers with when somebody asks what
 * this tenant can run.
 */
@RestController
@RequestMapping("/internal/mcp-pipeline-catalog-client")
public class McpPipelineCatalogClientController {

    private final ManagePipelinesUseCase definitions;

    public McpPipelineCatalogClientController(ManagePipelinesUseCase definitions) {
        this.definitions = definitions;
    }

    /** One page of the tenant's pipeline definitions. */
    @PostMapping("/list-pipelines")
    public PageResult<PipelineDefinitionSummary> listPipelines(@RequestBody ListRequest request) {
        TenantId tenant = InternalCaller.tenant(request.tenantId());
        Principal caller = InternalCaller.principal(request.callerId(), tenant);
        PageRequest page = PageRequest.of(request.current(), request.size());
        return InternalCaller.call(() -> definitions.list(caller, tenant, null, null, page));
    }

    /** The read's request: who asks, which tenant, and which page. */
    public record ListRequest(String callerId, String tenantId, Integer current, Integer size) {}
}
