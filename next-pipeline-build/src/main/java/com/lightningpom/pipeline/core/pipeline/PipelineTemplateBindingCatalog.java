package com.lightningpom.pipeline.core.pipeline;

import com.lightningpom.core.TenantId;
import java.util.UUID;

/**
 * The one question instantiation asks about a recipient-supplied resource: does this tenant own a live
 * one of that kind? Keeping it a port means the sharing use case does not depend on five stores, and
 * the adapter is where "a revoked agent is not bindable" lives.
 */
@FunctionalInterface
public interface PipelineTemplateBindingCatalog {

    boolean exists(TenantId tenant, PipelineTemplatePortability.ResourceType resourceType, UUID resourceId);
}
