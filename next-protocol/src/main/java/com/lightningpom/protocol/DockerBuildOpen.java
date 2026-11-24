package com.lightningpom.protocol;

import java.util.List;
import java.util.Objects;

/**
 * Asks one runner to build a container image from the repository it just cloned: the build context is the
 * same workspace {@link BuildOpen} uses, so a Dockerfile is a file in the repository rather than a tar the
 * control plane uploads (the build contract).
 *
 * <p>The frame is a sibling of {@link BuildOpen}, not an extension of it: a shell build has no Dockerfile and
 * an image build has no command, and one record with two nullable halves would let a sender put both in one
 * frame. The two frames share the request id space, the chunk stream and the one {@link BuildEnd}, so a
 * runner answers either with the same two frame types afterwards.
 *
 * <p>{@code dockerfile} is relative to the workspace and traversal-free - the runner joins it to the source
 * directory, so an absolute path or a {@code ..} segment would name a file the operator did not review.
 * {@code imageTag} is a Docker reference (lowercase repository, optional tag); the runner tags the image with
 * exactly this and nothing else, because the tag is what a later push or deploy names.
 *
 * <p>{@code expectedCommit} is the sibling of the shell frame's field: when the configuration asks to skip an
 * unchanged branch head, the runner compares it with the clone's HEAD and answers {@code skipped} without
 * calling the engine. A skipped container build also pushes nothing, which is the point of the option.
 *
 * <p>{@code artifactPaths} and {@code retentionDays} are the shell frame's fields for the same reasons: what a
 * release may collect from the workspace afterwards, and how long the runner keeps this configuration's
 * workspaces and artifacts.
 */
public record DockerBuildOpen(
        String requestId,
        String configId,
        long buildNo,
        String repositoryUrl,
        String branch,
        BuildAuth auth,
        String dockerfile,
        String imageTag,
        long timeoutMillis,
        String pushRegistryHost,
        DockerPullAuth pushAuth,
        String expectedCommit,
        List<String> artifactPaths,
        int retentionDays) {

    /** A build that stops at the tag: the shape every caller before M7-6b used. */
    public DockerBuildOpen(
            String requestId,
            String configId,
            long buildNo,
            String repositoryUrl,
            String branch,
            BuildAuth auth,
            String dockerfile,
            String imageTag,
            long timeoutMillis) {
        this(
                requestId,
                configId,
                buildNo,
                repositoryUrl,
                branch,
                auth,
                dockerfile,
                imageTag,
                timeoutMillis,
                null,
                null,
                null,
                List.of(),
                0);
    }

    /** A push with no skip rule: the shape M7-6b shipped. */
    public DockerBuildOpen(
            String requestId,
            String configId,
            long buildNo,
            String repositoryUrl,
            String branch,
            BuildAuth auth,
            String dockerfile,
            String imageTag,
            long timeoutMillis,
            String pushRegistryHost,
            DockerPullAuth pushAuth) {
        this(
                requestId,
                configId,
                buildNo,
                repositoryUrl,
                branch,
                auth,
                dockerfile,
                imageTag,
                timeoutMillis,
                pushRegistryHost,
                pushAuth,
                null);
    }

    /** The skip shape without artifacts: the M7-7 caller. */
    public DockerBuildOpen(
            String requestId,
            String configId,
            long buildNo,
            String repositoryUrl,
            String branch,
            BuildAuth auth,
            String dockerfile,
            String imageTag,
            long timeoutMillis,
            String pushRegistryHost,
            DockerPullAuth pushAuth,
            String expectedCommit) {
        this(
                requestId,
                configId,
                buildNo,
                repositoryUrl,
                branch,
                auth,
                dockerfile,
                imageTag,
                timeoutMillis,
                pushRegistryHost,
                pushAuth,
                expectedCommit,
                List.of(),
                0);
    }

    /** The same ceilings the sibling frame takes; one build is one build whichever way it runs. */
    public static final long MIN_TIMEOUT_MILLIS = BuildOpen.MIN_TIMEOUT_MILLIS;

    public static final long MAX_TIMEOUT_MILLIS = BuildOpen.MAX_TIMEOUT_MILLIS;
    public static final long DEFAULT_TIMEOUT_MILLIS = BuildOpen.DEFAULT_TIMEOUT_MILLIS;
    public static final int MAX_URL_CHARS = BuildOpen.MAX_URL_CHARS;
    public static final int MAX_BRANCH_CHARS = BuildOpen.MAX_BRANCH_CHARS;

    /** A Dockerfile path is short by nature; the ceiling matches the configuration's artifact paths. */
    public static final int MAX_DOCKERFILE_CHARS = 256;

    /** The same ceiling a Docker reference takes on the registry side. */
    public static final int MAX_IMAGE_TAG_CHARS = 255;

    private static final String UUID_SHAPE =
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";
    private static final String REF_CHARS = "[A-Za-z0-9][A-Za-z0-9._/-]*";
    private static final String PATH_CHARS = "[A-Za-z0-9][A-Za-z0-9._/-]*";

    /**
     * A repository path in lower case, optionally followed by one tag: {@code team/app}, {@code team/app:1.2}.
     * Digests are refused because a tag is what the runner can produce without asking a registry, and the
     * control plane does not want a value it cannot verify.
     */
    private static final String IMAGE_TAG_SHAPE =
            "[a-z0-9]+([._-][a-z0-9]+)*(/[a-z0-9]+([._-][a-z0-9]+)*)*(:[A-Za-z0-9_][A-Za-z0-9._-]{0,127})?";

    public DockerBuildOpen {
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
            throw new IllegalArgumentException(
                    "repositoryUrl does not carry credentials - the repository row is where a secret lives");
        }
        Objects.requireNonNull(branch, "branch");
        if (branch.isEmpty() || branch.length() > MAX_BRANCH_CHARS || !branch.matches(REF_CHARS)) {
            throw new IllegalArgumentException(
                    "branch must be 1 to " + MAX_BRANCH_CHARS + " reference characters, got " + branch);
        }
        Objects.requireNonNull(dockerfile, "dockerfile");
        if (dockerfile.isEmpty()
                || dockerfile.length() > MAX_DOCKERFILE_CHARS
                || dockerfile.startsWith("/")
                || dockerfile.contains("..")
                || !dockerfile.matches(PATH_CHARS + "(/" + PATH_CHARS + ")*")) {
            throw new IllegalArgumentException(
                    "dockerfile is a relative, traversal-free path within the workspace, got " + dockerfile);
        }
        Objects.requireNonNull(imageTag, "imageTag");
        if (imageTag.isEmpty() || imageTag.length() > MAX_IMAGE_TAG_CHARS || !imageTag.matches(IMAGE_TAG_SHAPE)) {
            throw new IllegalArgumentException(
                    "imageTag is a lower-case Docker reference with an optional tag, got " + imageTag);
        }
        if ((pushRegistryHost == null) != (pushAuth == null)) {
            throw new IllegalArgumentException("a push carries both a registry host and its credential, or neither");
        }
        if (pushRegistryHost != null) {
            if (pushRegistryHost.isBlank() || pushRegistryHost.length() > 255) {
                throw new IllegalArgumentException("pushRegistryHost must be 1 to 255 characters");
            }
            WireText.requireNoControl(pushRegistryHost, "pushRegistryHost");
            if (!pushRegistryHost.matches("[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?(:[0-9]{1,5})?")) {
                throw new IllegalArgumentException(
                        "pushRegistryHost is a host name or address with an optional port, got " + pushRegistryHost);
            }
        }
        if (timeoutMillis < MIN_TIMEOUT_MILLIS || timeoutMillis > MAX_TIMEOUT_MILLIS) {
            throw new IllegalArgumentException("timeoutMillis must be between " + MIN_TIMEOUT_MILLIS + " and "
                    + MAX_TIMEOUT_MILLIS + ", got " + timeoutMillis);
        }
        if (expectedCommit != null && !BuildOpen.isCommit(expectedCommit)) {
            throw new IllegalArgumentException(
                    "expectedCommit is a lower-case SHA-1 or SHA-256 object name, got '" + expectedCommit + "'");
        }
        artifactPaths = BuildOpen.artifacts(artifactPaths);
        retentionDays = BuildOpen.retention(retentionDays);
    }

    private static String authorityOf(String url) {
        int start = "https://".length();
        int slash = url.indexOf('/', start);
        return slash < 0 ? url.substring(start) : url.substring(start, slash);
    }
}
