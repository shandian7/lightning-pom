package com.lightningpom.core.build;

/**
 * What one build configuration produces.
 *
 * <p>{@code SHELL} runs the configured command in the cloned workspace and keeps whatever the command wrote
 * (the artifact paths). {@code DOCKER} asks the runner's engine to build an image from the same workspace:
 * the clone still happens, because a Dockerfile is a file in the repository, and the tag the build writes
 * is what a push or a deploy names later.
 *
 * <p>The two are one column with a CHECK rather than a subtype: the run row, the history, the audit verbs and
 * the console screen are the same for both, and a build that is neither has no meaning to record.
 */
public enum BuildType {
    SHELL,
    DOCKER;

    /**
     * The wire spelling, with the one default the API documents: a request that says nothing about the type
     * asks for the shape that existed before container builds, rather than failing on an absent field.
     */
    public static BuildType of(String value) {
        if (value == null || value.isBlank()) {
            return SHELL;
        }
        return valueOf(value.trim());
    }
}
