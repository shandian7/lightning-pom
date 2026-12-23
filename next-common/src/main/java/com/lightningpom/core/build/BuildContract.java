package com.lightningpom.core.build;

/**
 * The validation constants the build contract records and the build domain share.
 *
 * <p>{@code BuildJob}, {@code BuildOutcome} and the SVN jobs live in the shared kernel because the runner
 * and the agent speak them across a process boundary, while {@code BuildRun} and {@code BuildConfig} stay
 * with the build service that owns those rows. A constant both sides read therefore needs one home: it
 * lives here, and the domain classes point at it instead of repeating the literal.
 */
public final class BuildContract {

    /** The shape of a commit object name: a lower-case SHA-1 or SHA-256. */
    public static final String COMMIT_SHAPE = "[0-9a-f]{40}|[0-9a-f]{64}";

    /** How many artifact paths one build may collect. */
    public static final int MAX_ARTIFACT_PATHS = 8;

    /** How long one artifact path may be. */
    public static final int MAX_ARTIFACT_PATH_CHARS = 256;

    /** How long a build keeps its workspaces and artifacts, in days. */
    public static final int MAX_RETENTION_DAYS = 365;

    private BuildContract() {}
}
