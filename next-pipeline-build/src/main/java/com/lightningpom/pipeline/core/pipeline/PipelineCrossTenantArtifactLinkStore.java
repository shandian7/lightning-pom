package com.lightningpom.pipeline.core.pipeline;

/** Append-only persistence for cross-tenant child artifact references. */
public interface PipelineCrossTenantArtifactLinkStore {

    PipelineCrossTenantArtifactLink link(PipelineCrossTenantArtifactLink link);
}
