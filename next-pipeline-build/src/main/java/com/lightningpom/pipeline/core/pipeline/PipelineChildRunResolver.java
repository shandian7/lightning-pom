package com.lightningpom.pipeline.core.pipeline;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Resolves the authoritative child run for one parent stage. */
public final class PipelineChildRunResolver {

    private final PipelineCrossTenantRunLinkStore links;

    public PipelineChildRunResolver(PipelineCrossTenantRunLinkStore links) {
        this.links = Objects.requireNonNull(links, "links");
    }

    public Optional<ChildRun> resolve(
            UUID parentTenantId, UUID parentRunId, UUID parentStageRunId, UUID cachedSubRunId) {
        Optional<PipelineCrossTenantRunLink> link = links.find(parentTenantId, parentRunId, parentStageRunId);
        if (link.isPresent()) {
            PipelineCrossTenantRunLink found = link.orElseThrow();
            return Optional.of(new ChildRun(found.childTenantId(), found.childRunId(), true, found.id()));
        }
        return cachedSubRunId == null
                ? Optional.empty()
                : Optional.of(new ChildRun(parentTenantId, cachedSubRunId, false, null));
    }

    public record ChildRun(UUID tenantId, UUID runId, boolean crossTenant, UUID linkId) {}
}
