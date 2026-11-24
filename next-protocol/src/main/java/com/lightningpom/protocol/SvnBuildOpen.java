package com.lightningpom.protocol;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Asks one runner to check out an SVN repository and run one build command (M13b-2).
 *
 * <p>It is a sibling of {@link BuildOpen}, not a field on it: the clone step is different enough that the
 * revision and the svn URL are the payload, while the output stream and the single end frame stay the same.
 * The runner advertises {@code build.svn} only when its system svn client answered; the control plane checks
 * that capability before sending this frame.
 *
 * <p>{@code revision} is null or {@code HEAD} for the repository head, or a decimal revision to pin the
 * checkout. M13b-3 adds the stored {@code source_revision} and the sub-path/depth rules; this frame already
 * carries the revision so the CLI adapter can be exercised without a second protocol change.
 *
 * <p>The credential is the repository row's opened envelope, exactly as {@link BuildOpen#auth()} carries a
 * git credential: one frame, redacted toString, never the audit chain. The URL carries no credential.
 */
public record SvnBuildOpen(
        String requestId,
        String configId,
        long buildNo,
        String repositoryUrl,
        String revision,
        BuildAuth auth,
        String buildCommand,
        long timeoutMillis,
        List<String> artifactPaths,
        int retentionDays,
        String expectedRevision,
        String depth,
        String trustAnchor) {

    public static final long MIN_TIMEOUT_MILLIS = 1_000;
    public static final long MAX_TIMEOUT_MILLIS = 24L * 60 * 60 * 1000;
    public static final long DEFAULT_TIMEOUT_MILLIS = 30L * 60 * 1000;

    public static final int MAX_URL_CHARS = 512;
    public static final int MAX_REVISION_CHARS = 20;
    public static final int MAX_COMMAND_CHARS = 65_536;
    public static final int MAX_ARTIFACTS = 8;
    public static final int MAX_ARTIFACT_PATH_CHARS = 256;
    public static final int MAX_RETENTION_DAYS = 365;
    public static final int MAX_TRUST_ANCHOR_CHARS = 8_192;

    private static final String UUID_SHAPE =
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";

    public SvnBuildOpen {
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
        int schemeEnd = repositoryUrl.indexOf("://");
        if (schemeEnd < 0) {
            throw new IllegalArgumentException("repositoryUrl uses http, https, svn or svn+ssh");
        }
        String scheme = repositoryUrl.substring(0, schemeEnd + 3);
        if (!scheme.equals("http://")
                && !scheme.equals("https://")
                && !scheme.equals("svn://")
                && !scheme.equals("svn+ssh://")) {
            throw new IllegalArgumentException("repositoryUrl uses http, https, svn or svn+ssh");
        }
        if ((scheme.equals("http://") || scheme.equals("https://") || scheme.equals("svn://"))
                && repositoryUrl.substring(scheme.length()).contains("@")) {
            throw new IllegalArgumentException(
                    "repositoryUrl does not carry credentials - the repository row is where a secret lives");
        }
        if (scheme.equals("svn+ssh://")) {
            int at = repositoryUrl.indexOf('@');
            int slash = repositoryUrl.indexOf('/', scheme.length());
            if (at >= 0
                    && (slash < 0 || at < slash)
                    && repositoryUrl.substring(scheme.length(), at).contains(":")) {
                throw new IllegalArgumentException(
                        "repositoryUrl does not carry credentials - the repository row is where a secret lives");
            }
        }
        if (revision != null && !revision.isBlank() && !revision.matches("HEAD|[0-9]{1,18}")) {
            throw new IllegalArgumentException("revision is HEAD or a decimal SVN revision");
        }
        if (expectedRevision != null && !expectedRevision.matches("[0-9]{1,18}")) {
            throw new IllegalArgumentException("expectedRevision is a decimal SVN revision");
        }
        if (depth != null && !Set.of("empty", "files", "immediates", "infinity").contains(depth)) {
            throw new IllegalArgumentException("depth is empty, files, immediates or infinity");
        }
        if (trustAnchor != null) {
            if (trustAnchor.length() > MAX_TRUST_ANCHOR_CHARS) {
                throw new IllegalArgumentException("trustAnchor is at most " + MAX_TRUST_ANCHOR_CHARS + " characters");
            }
            WireText.requireWellFormed(trustAnchor, "trustAnchor");
        }
        Objects.requireNonNull(buildCommand, "buildCommand");
        if (buildCommand.isBlank() || buildCommand.length() > MAX_COMMAND_CHARS) {
            throw new IllegalArgumentException("buildCommand must be 1 to " + MAX_COMMAND_CHARS + " characters");
        }
        if (timeoutMillis < MIN_TIMEOUT_MILLIS || timeoutMillis > MAX_TIMEOUT_MILLIS) {
            throw new IllegalArgumentException("timeoutMillis must be between " + MIN_TIMEOUT_MILLIS + " and "
                    + MAX_TIMEOUT_MILLIS + ", got " + timeoutMillis);
        }
        artifactPaths = artifacts(artifactPaths);
        retentionDays = retention(retentionDays);
    }

    /** The pre-M13b-4 shape: the same build without a certificate trust anchor. */
    public SvnBuildOpen(
            String requestId,
            String configId,
            long buildNo,
            String repositoryUrl,
            String revision,
            BuildAuth auth,
            String buildCommand,
            long timeoutMillis,
            List<String> artifactPaths,
            int retentionDays,
            String expectedRevision,
            String depth) {
        this(
                requestId,
                configId,
                buildNo,
                repositoryUrl,
                revision,
                auth,
                buildCommand,
                timeoutMillis,
                artifactPaths,
                retentionDays,
                expectedRevision,
                depth,
                null);
    }

    /** The minimal shape a test or a first caller uses: no artifacts, no pruning, no skip. */
    public SvnBuildOpen(
            String requestId,
            String configId,
            long buildNo,
            String repositoryUrl,
            String revision,
            BuildAuth auth,
            String buildCommand,
            long timeoutMillis) {
        this(
                requestId,
                configId,
                buildNo,
                repositoryUrl,
                revision,
                auth,
                buildCommand,
                timeoutMillis,
                List.of(),
                0,
                null,
                null);
    }

    /** The pre-M13b-3 shape: no expected revision. */
    public SvnBuildOpen(
            String requestId,
            String configId,
            long buildNo,
            String repositoryUrl,
            String revision,
            BuildAuth auth,
            String buildCommand,
            long timeoutMillis,
            List<String> artifactPaths,
            int retentionDays) {
        this(
                requestId,
                configId,
                buildNo,
                repositoryUrl,
                revision,
                auth,
                buildCommand,
                timeoutMillis,
                artifactPaths,
                retentionDays,
                null,
                null);
    }

    /** The M13b-3 shape with an expected revision but no depth override. */
    public SvnBuildOpen(
            String requestId,
            String configId,
            long buildNo,
            String repositoryUrl,
            String revision,
            BuildAuth auth,
            String buildCommand,
            long timeoutMillis,
            List<String> artifactPaths,
            int retentionDays,
            String expectedRevision) {
        this(
                requestId,
                configId,
                buildNo,
                repositoryUrl,
                revision,
                auth,
                buildCommand,
                timeoutMillis,
                artifactPaths,
                retentionDays,
                expectedRevision,
                null);
    }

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

    static int retention(int days) {
        if (days != 0 && (days < 1 || days > MAX_RETENTION_DAYS)) {
            throw new IllegalArgumentException(
                    "retentionDays is 0 (do not prune) or between 1 and " + MAX_RETENTION_DAYS + ", got " + days);
        }
        return days;
    }

    @Override
    public String toString() {
        return "SvnBuildOpen[requestId=" + requestId + ", configId=" + configId + ", buildNo=" + buildNo + ", url="
                + repositoryUrl + ", revision=" + (revision == null ? "HEAD" : revision) + ", auth=" + auth
                + ", trustAnchor=" + (trustAnchor == null ? "none" : "configured") + "]";
    }
}
