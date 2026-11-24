package com.lightningpom.protocol;

import java.util.List;
import java.util.Objects;

/**
 * Asks one runner to run one build: clone the repository at the branch, execute the command in the source
 * directory, and stream the output back as {@link BuildLogChunk} frames until one {@link BuildEnd}.
 *
 * <p>{@code configId} and {@code buildNo} name the workspace on the runner machine
 * ({@code build/<configId>/<buildNo>/source}); both become path segments, so the frame refuses anything that
 * is not a plain UUID and a positive number before a runner ever sees them. The control plane mints the
 * build number when it queues the build (M7-5); the runner never invents one.
 *
 * <p>{@code auth} is absent for a public repository. When present it is opened from the repository row's
 * envelope on the control plane and travels like {@link DockerPullAuth}: one frame, redacted toString, never
 * the audit chain. The URL itself carries no credential - the row, not the URL, is where a secret lives.
 *
 * <p>{@code timeoutMillis} bounds the whole build (clone plus command), not the command alone: a build is a
 * long task and is not subject to the synchronous command channel's ten-minute ceiling. The ceiling here is
 * a day, the floor one second; the default a sender applies when the configuration names none is thirty
 * minutes.
 *
 * <p>{@code expectedCommit} is the commit the last successful run of this configuration built, sent only when
 * the configuration asks to skip unchanged heads. The runner compares it with the HEAD it just cloned and
 * answers {@link BuildEnd} with {@code skipped} instead of running the command; null means "build whatever
 * the branch points at", the only shape every caller before M7-7 used.
 *
 * <p>{@code artifactPaths} is what the configuration promised a release can collect: paths relative to the
 * cloned workspace. After a successful build the runner copies each file and packs each directory as a
 * {@code .tar.gz} into its artifact root, so this frame is what makes a later release possible. An empty list
 * is the shape every caller before M7-8 used and means "collect nothing".
 *
 * <p>{@code retentionDays} is how long the runner keeps this configuration's workspaces and artifacts.
 * Zero means "do not prune", the pre-M7-8 shape; a real configuration always sends 1 to 365.
 */
public record BuildOpen(
        String requestId,
        String configId,
        long buildNo,
        String repositoryUrl,
        String branch,
        BuildAuth auth,
        String buildCommand,
        long timeoutMillis,
        String expectedCommit,
        List<String> artifactPaths,
        int retentionDays) {

    /** The shape every caller before the skip rule used: no expected commit, no artifacts, no pruning. */
    public BuildOpen(
            String requestId,
            String configId,
            long buildNo,
            String repositoryUrl,
            String branch,
            BuildAuth auth,
            String buildCommand,
            long timeoutMillis) {
        this(requestId, configId, buildNo, repositoryUrl, branch, auth, buildCommand, timeoutMillis, null);
    }

    /** The skip shape without artifacts: the M7-7 caller. */
    public BuildOpen(
            String requestId,
            String configId,
            long buildNo,
            String repositoryUrl,
            String branch,
            BuildAuth auth,
            String buildCommand,
            long timeoutMillis,
            String expectedCommit) {
        this(
                requestId,
                configId,
                buildNo,
                repositoryUrl,
                branch,
                auth,
                buildCommand,
                timeoutMillis,
                expectedCommit,
                List.of(),
                0);
    }

    public static final long MIN_TIMEOUT_MILLIS = 1_000;
    public static final long MAX_TIMEOUT_MILLIS = 24L * 60 * 60 * 1000;
    public static final long DEFAULT_TIMEOUT_MILLIS = 30L * 60 * 1000;

    /** One SHA-1 or SHA-256 object name, lower case as git prints it. */
    public static final int MAX_COMMIT_CHARS = 64;

    /** The same ceiling the configuration takes: eight declared paths, each at most 256 characters. */
    public static final int MAX_ARTIFACTS = 8;

    public static final int MAX_ARTIFACT_PATH_CHARS = 256;

    /** The same ceiling the configuration takes for its retention window. */
    public static final int MAX_RETENTION_DAYS = 365;

    /** The same ceiling the repository row's url takes (GitUrls.MAX_CHARS). */
    public static final int MAX_URL_CHARS = 512;

    /** The same ceiling the configuration's branch takes (BuildConfig.MAX_BRANCH_CHARS). */
    public static final int MAX_BRANCH_CHARS = 128;

    /** The same ceiling the script body and the build command take (BuildConfig.MAX_COMMAND_CHARS). */
    public static final int MAX_COMMAND_CHARS = 65_536;

    private static final String UUID_SHAPE =
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";
    private static final String REF_CHARS = "[A-Za-z0-9][A-Za-z0-9._/-]*";

    public BuildOpen {
        Objects.requireNonNull(requestId, "requestId");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
        WireText.requireWellFormed(requestId, "requestId");
        Objects.requireNonNull(configId, "configId");
        if (!configId.matches(UUID_SHAPE)) {
            throw new IllegalArgumentException("configId must be a UUID, got " + configId);
        }
        if (buildNo < 1) {
            throw new IllegalArgumentException("buildNo must be at least 1, got " + buildNo);
        }
        Objects.requireNonNull(repositoryUrl, "repositoryUrl");
        if (repositoryUrl.isBlank() || repositoryUrl.length() > MAX_URL_CHARS) {
            throw new IllegalArgumentException("repositoryUrl must be 1 to " + MAX_URL_CHARS + " characters");
        }
        WireText.requireNoControl(repositoryUrl, "repositoryUrl");
        if (!repositoryUrl.startsWith("https://")
                && !repositoryUrl.startsWith("ssh://")
                && !repositoryUrl.matches("[A-Za-z0-9._-]+@[A-Za-z0-9.-]+:\\S+")) {
            throw new IllegalArgumentException(
                    "repositoryUrl is an https URL or an ssh spelling (ssh:// or git@host:path)");
        }
        if (repositoryUrl.startsWith("https://") && authorityOf(repositoryUrl).contains("@")) {
            // The row's own validation refuses this; the frame refuses it again rather than trust the
            // sender, because a credential in the URL would reach git as an argument and `ps`.
            throw new IllegalArgumentException(
                    "repositoryUrl does not carry credentials - the repository row is where a secret lives");
        }
        Objects.requireNonNull(branch, "branch");
        if (branch.isEmpty() || branch.length() > MAX_BRANCH_CHARS || !branch.matches(REF_CHARS)) {
            throw new IllegalArgumentException(
                    "branch must be 1 to " + MAX_BRANCH_CHARS + " reference characters, got " + branch);
        }
        Objects.requireNonNull(buildCommand, "buildCommand");
        if (buildCommand.isBlank() || buildCommand.length() > MAX_COMMAND_CHARS) {
            throw new IllegalArgumentException("buildCommand must be 1 to " + MAX_COMMAND_CHARS + " characters");
        }
        if (timeoutMillis < MIN_TIMEOUT_MILLIS || timeoutMillis > MAX_TIMEOUT_MILLIS) {
            throw new IllegalArgumentException("timeoutMillis must be between " + MIN_TIMEOUT_MILLIS + " and "
                    + MAX_TIMEOUT_MILLIS + ", got " + timeoutMillis);
        }
        if (expectedCommit != null && !isCommit(expectedCommit)) {
            throw new IllegalArgumentException(
                    "expectedCommit is a lower-case SHA-1 or SHA-256 object name, got '" + expectedCommit + "'");
        }
        artifactPaths = artifacts(artifactPaths);
        retentionDays = retention(retentionDays);
    }

    /** The one spelling a git object name has on the wire: 40 or 64 lower-case hex characters. */
    static boolean isCommit(String value) {
        return value.matches("[0-9a-f]{40}|[0-9a-f]{64}");
    }

    /**
     * The artifact list every caller shares, shell and container alike: relative, traversal-free paths, no
     * more than eight. Empty is the pre-M7-8 shape, not a configuration a real build sends.
     */
    static List<String> artifacts(List<String> paths) {
        if (paths == null) {
            throw new IllegalArgumentException("artifactPaths must be a list, empty when there are none");
        }
        if (paths.size() > MAX_ARTIFACTS) {
            throw new IllegalArgumentException("at most " + MAX_ARTIFACTS + " artifact paths, got " + paths.size());
        }
        for (String path : paths) {
            if (path == null
                    || path.isEmpty()
                    || path.length() > MAX_ARTIFACT_PATH_CHARS
                    || path.startsWith("/")
                    || path.contains("..")
                    || !path.matches("[A-Za-z0-9][A-Za-z0-9._/-]*")) {
                throw new IllegalArgumentException("an artifact path is relative, traversal-free and at most "
                        + MAX_ARTIFACT_PATH_CHARS + " characters, got '" + path + "'");
            }
        }
        return List.copyOf(paths);
    }

    /** Zero is the pre-M7-8 shape; a real configuration sends the 1..365 it stored. */
    static int retention(int days) {
        if (days != 0 && (days < 1 || days > MAX_RETENTION_DAYS)) {
            throw new IllegalArgumentException(
                    "retentionDays is 0 (do not prune) or between 1 and " + MAX_RETENTION_DAYS + ", got " + days);
        }
        return days;
    }

    /** The part between {@code https://} and the first slash: user info would live here, a path may not. */
    private static String authorityOf(String url) {
        int start = "https://".length();
        int slash = url.indexOf('/', start);
        return slash < 0 ? url.substring(start) : url.substring(start, slash);
    }
}
