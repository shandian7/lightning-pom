package com.lightningpom.core.build;

import java.util.List;

/** How one build configuration builds and collects artifacts. */
public record BuildConfigRecipe(
        BuildType type,
        String buildCommand,
        String dockerfile,
        String imageTag,
        List<String> artifactPaths,
        int retentionDays) {}
