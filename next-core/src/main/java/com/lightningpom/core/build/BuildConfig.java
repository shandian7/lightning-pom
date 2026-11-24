package com.lightningpom.core.build;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * One named build a tenant can run: which repository, which ref, what to execute and what to collect.
 *
 * <p>The command is stored as written - variable expansion happens at run time and reuses the script
 * library's layer (the build contract): what is stored is what an operator reviewed,
 * not a half-rendered template. Artifact paths are declared, not discovered: the packaging step (M7-8)
 * collects exactly these, so a build that writes elsewhere answers "nothing to ship" instead of guessing.
 *
 * <p>Refs are plain names ("main", "v1.2.0", "release/1.x") - the clone pins a branch or tag by name and
 * never by a raw SHA, so the record answers "what does this build track" rather than "what did it once
 * build".
 *
 * <p>{@code newCommitOnly} is the automatic triggers' filter: a webhook or cron start compares the branch head
 * with the commit the last successful run built and answers {@code UP_TO_DATE} instead of building again. A
 * manual start always builds - an operator asking for a run is not a timer to be suppressed.
 */
public record BuildConfig(
        UUID id,
        TenantId tenant,
        String name,
        UUID repositoryId,
        String branch,
        String buildCommand,
        BuildType type,
        String dockerfile,
        String imageTag,
        List<String> artifactPaths,
        int retentionDays,
        Instant createdAt,
        String createdBy,
        Instant updatedAt,
        String updatedBy,
        String scheduleCron,
        boolean newCommitOnly) {

    public static final int MAX_NAME_CHARS = 64;
    public static final int MAX_BRANCH_CHARS = 128;
    /** The same ceiling the script body takes: a build is a longer program, not an unbounded one. */
    public static final int MAX_COMMAND_CHARS = 65_536;

    public static final int MAX_ARTIFACT_PATHS = 8;
    public static final int MAX_ARTIFACT_PATH_CHARS = 256;
    public static final int MAX_RETENTION_DAYS = 365;
    public static final int MAX_DOCKERFILE_CHARS = 256;
    public static final int MAX_IMAGE_TAG_CHARS = 255;

    /** The Dockerfile a container build reads when the configuration does not name one. */
    public static final String DEFAULT_DOCKERFILE = "Dockerfile";

    private static final String REF_CHARS = "[A-Za-z0-9][A-Za-z0-9._/-]*";
    private static final String PATH_CHARS = "[A-Za-z0-9][A-Za-z0-9._/-]*";

    /**
     * A Docker reference in lower case with an optional tag: the runner tags exactly this and a later push
     * names it. Digests are refused for the same reason the frame refuses them - the runner cannot mint one.
     */
    private static final String IMAGE_TAG_SHAPE =
            "[a-z0-9]+([._-][a-z0-9]+)*(/[a-z0-9]+([._-][a-z0-9]+)*)*(:[A-Za-z0-9_][A-Za-z0-9._-]{0,127})?";

    /**
     * The shape every row had before container builds existed: a shell build, no Dockerfile, no tag. Kept as a
     * constructor so a caller that has nothing to say about the type says nothing rather than "SHELL" twice.
     */
    public BuildConfig(
            UUID id,
            TenantId tenant,
            String name,
            UUID repositoryId,
            String branch,
            String buildCommand,
            List<String> artifactPaths,
            int retentionDays,
            Instant createdAt,
            String createdBy,
            Instant updatedAt,
            String updatedBy) {
        this(
                id,
                tenant,
                name,
                repositoryId,
                branch,
                buildCommand,
                BuildType.SHELL,
                null,
                null,
                artifactPaths,
                retentionDays,
                createdAt,
                createdBy,
                updatedAt,
                updatedBy,
                null);
    }

    /** The legacy shell shape plus a timer: no type, Dockerfile or image tag to repeat. */
    public BuildConfig(
            UUID id,
            TenantId tenant,
            String name,
            UUID repositoryId,
            String branch,
            String buildCommand,
            List<String> artifactPaths,
            int retentionDays,
            Instant createdAt,
            String createdBy,
            Instant updatedAt,
            String updatedBy,
            String scheduleCron) {
        this(
                id,
                tenant,
                name,
                repositoryId,
                branch,
                buildCommand,
                BuildType.SHELL,
                null,
                null,
                artifactPaths,
                retentionDays,
                createdAt,
                createdBy,
                updatedAt,
                updatedBy,
                scheduleCron);
    }

    /** The pre-cron constructor every existing caller still uses: a configuration with no timer. */
    public BuildConfig(
            UUID id,
            TenantId tenant,
            String name,
            UUID repositoryId,
            String branch,
            String buildCommand,
            BuildType type,
            String dockerfile,
            String imageTag,
            List<String> artifactPaths,
            int retentionDays,
            Instant createdAt,
            String createdBy,
            Instant updatedAt,
            String updatedBy) {
        this(
                id,
                tenant,
                name,
                repositoryId,
                branch,
                buildCommand,
                type,
                dockerfile,
                imageTag,
                artifactPaths,
                retentionDays,
                createdAt,
                createdBy,
                updatedAt,
                updatedBy,
                null);
    }

    /** The pre-skip constructor: a timer without the "only a new commit builds" filter. */
    public BuildConfig(
            UUID id,
            TenantId tenant,
            String name,
            UUID repositoryId,
            String branch,
            String buildCommand,
            BuildType type,
            String dockerfile,
            String imageTag,
            List<String> artifactPaths,
            int retentionDays,
            Instant createdAt,
            String createdBy,
            Instant updatedAt,
            String updatedBy,
            String scheduleCron) {
        this(
                id,
                tenant,
                name,
                repositoryId,
                branch,
                buildCommand,
                type,
                dockerfile,
                imageTag,
                artifactPaths,
                retentionDays,
                createdAt,
                createdBy,
                updatedAt,
                updatedBy,
                scheduleCron,
                false);
    }

    public BuildConfig {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenant, "tenant");
        name = requireText(name, "name", MAX_NAME_CHARS);
        Objects.requireNonNull(repositoryId, "repositoryId");
        branch = requireRef(branch, "branch", MAX_BRANCH_CHARS);
        Objects.requireNonNull(type, "type");
        if (type == BuildType.DOCKER) {
            // A context build still reads the repository's Dockerfile, so the command is not part of it; the
            // tag is, because that is the name everything downstream uses.
            if (buildCommand != null && buildCommand.length() > MAX_COMMAND_CHARS) {
                throw new IllegalArgumentException("a build command is at most " + MAX_COMMAND_CHARS
                        + " characters, got " + buildCommand.length());
            }
            dockerfile = requireDockerfile(dockerfile);
            imageTag = requireImageTag(imageTag);
        } else {
            if (buildCommand == null || buildCommand.isBlank()) {
                throw new IllegalArgumentException("a shell build needs a command");
            }
            if (buildCommand.length() > MAX_COMMAND_CHARS) {
                throw new IllegalArgumentException("a build command is at most " + MAX_COMMAND_CHARS
                        + " characters, got " + buildCommand.length());
            }
            if ((dockerfile != null && !dockerfile.isBlank()) || (imageTag != null && !imageTag.isBlank())) {
                throw new IllegalArgumentException(
                        "a shell build has no Dockerfile and no image tag; set type to DOCKER to use them");
            }
            dockerfile = null;
            imageTag = null;
        }
        artifactPaths = requireArtifactPaths(artifactPaths);
        if (retentionDays < 1 || retentionDays > MAX_RETENTION_DAYS) {
            throw new IllegalArgumentException(
                    "retention days must be between 1 and " + MAX_RETENTION_DAYS + ", got " + retentionDays);
        }
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(createdBy, "createdBy");
        Objects.requireNonNull(updatedAt, "updatedAt");
        Objects.requireNonNull(updatedBy, "updatedBy");
        scheduleCron = scheduleCron == null || scheduleCron.isBlank() ? null : scheduleCron.trim();
        if (scheduleCron != null) {
            CronSchedule.parse(scheduleCron);
        }
    }

    private static String requireText(String value, String field, int max) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("a " + field + " is required");
        }
        String trimmed = value.trim();
        if (trimmed.length() > max) {
            throw new IllegalArgumentException(
                    "a " + field + " is at most " + max + " characters, got " + value.length());
        }
        return trimmed;
    }

    private static String requireRef(String value, String field, int max) {
        String trimmed = requireText(value, field, max);
        if (!trimmed.matches(REF_CHARS)) {
            throw new IllegalArgumentException("a " + field + " is letters, digits, dots, slashes and"
                    + " underscores starting with an alphanumeric, got '" + trimmed + "'");
        }
        return trimmed;
    }

    /**
     * One path per line, stored as the newline-joined list. Each is relative to the build's workspace, and
     * both traversals are refused: the packaging step ships exactly what these name, so a path that leaves
     * the workspace is not a quirk, it is the wrong row.
     */
    private static List<String> requireArtifactPaths(List<String> paths) {
        if (paths == null || paths.isEmpty()) {
            throw new IllegalArgumentException("at least one artifact path is required");
        }
        if (paths.size() > MAX_ARTIFACT_PATHS) {
            throw new IllegalArgumentException(
                    "at most " + MAX_ARTIFACT_PATHS + " artifact paths, got " + paths.size());
        }
        List<String> cleaned = new ArrayList<>();
        for (String path : paths) {
            String trimmed = requireText(path, "artifact path", MAX_ARTIFACT_PATH_CHARS);
            if (trimmed.startsWith("/")
                    || trimmed.contains("..")
                    || !trimmed.matches(PATH_CHARS + "(/" + PATH_CHARS + ")*")) {
                throw new IllegalArgumentException("an artifact path is relative, traversal-free and made of"
                        + " letters, digits, dots, slashes and underscores, got '" + trimmed + "'");
            }
            cleaned.add(trimmed);
        }
        return List.copyOf(cleaned);
    }

    /** Relative, traversal-free, and never empty: blank means the conventional name, not "any file". */
    private static String requireDockerfile(String value) {
        if (value == null || value.isBlank()) {
            return DEFAULT_DOCKERFILE;
        }
        String trimmed = value.trim();
        if (trimmed.length() > MAX_DOCKERFILE_CHARS
                || trimmed.startsWith("/")
                || trimmed.contains("..")
                || !trimmed.matches(PATH_CHARS + "(/" + PATH_CHARS + ")*")) {
            throw new IllegalArgumentException(
                    "a dockerfile is a relative, traversal-free path within the workspace, got '" + trimmed + "'");
        }
        return trimmed;
    }

    private static String requireImageTag(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("a container build needs an image tag");
        }
        String trimmed = value.trim();
        if (trimmed.length() > MAX_IMAGE_TAG_CHARS || !trimmed.matches(IMAGE_TAG_SHAPE)) {
            throw new IllegalArgumentException(
                    "an image tag is a lower-case Docker reference with an optional tag, got '" + trimmed + "'");
        }
        return trimmed;
    }

    @Override
    public String toString() {
        return "BuildConfig[id=" + id + ", name=" + name + "]";
    }
}
