package com.lightningpom.pipeline.core.pipeline;

/** Where the artifact root and manifest live, and what the manifest sums to. */
public record ArtifactManifest(
        String artifactRoot, String manifestPath, String manifestSha256, int fileCount, long totalBytes) {}
