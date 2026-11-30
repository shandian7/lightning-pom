package com.lightningpom.core.pipeline;

/** Append-only persistence for cross-tenant child artifact references. */
public interface PipelineCrossTenantArtifactLinkStore {

    PipelineCrossTenantArtifactLink link(PipelineCrossTenantArtifactLink link);
}
