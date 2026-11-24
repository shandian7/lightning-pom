package com.lightningpom.core.build;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One target's row of a release request: the machine, the root/path it lands in, and what was delivered there.
 *
 * <p>{@link BuildReleaseBatch} is the request and the aggregate; this record is the per-target half. The same
 * run may be shipped again, to another target or after a failure, and a target's failure must not rewrite the
 * build's history. The row names the batch it belongs to, the agent and the root/path it lands in, the optional
 * scripts that guard the landing, and what was actually delivered.
 *
 * <p>{@code targetPath} is a directory relative to a root the target agent serves. The agent does not
 * create directories, so the path must already exist (a pre script is the natural place to make it); the
 * orchestrator joins each artifact's generated name onto it. The shape is checked here rather than left
 * to the agent: an absolute path, a {@code ..} segment or a trailing slash is a request to fix, not a
 * transfer to send and have refused.
 *
 * <p>{@code artifactCount} and {@code artifactBytes} are what landed, not what the manifest listed. A
 * failed release therefore still answers "how far did it get", and a succeeded one answers "what does the
 * target now hold". The counts are zero while the row is running.
 *
 * <p>{@code requestedBy} is the operator whose session asked for the release; it is also the actor the
 * outcome event names, because the orchestration runs after the request has returned and nobody else was
 * there to be named.
 */
public record BuildRelease(
        UUID id,
        UUID batchId,
        TenantId tenant,
        UUID configId,
        UUID runId,
        BuildReleaseStatus status,
        AgentId targetAgentId,
        String rootId,
        String targetPath,
        boolean replaceExisting,
        UUID preScriptId,
        UUID postScriptId,
        String requestedBy,
        Instant requestedAt,
        Instant startedAt,
        Instant finishedAt,
        int artifactCount,
        long artifactBytes,
        String failureReason,
        String failureDetail) {

    /**
     * The platform's reasons a release fails. A reason is a word the console branches on and the operator
     * filters by; the sentence explaining it travels in {@code failureDetail}. The first two are the
     * request's premise (the run never succeeded, or it is already being released) and are answered by the
     * start route with 409; the rest are outcomes of the second hop.
     */
    public static final String NOT_SUCCEEDED = "NOT_SUCCEEDED";

    public static final String ALREADY_RUNNING = "ALREADY_RUNNING";

    /** The runner row exists but no longer has a session, or the session ended mid-release. */
    public static final String RUNNER_LOST = "RUNNER_LOST";

    /** The run's artifact directory has no manifest: nothing was collected, or retention removed it. */
    public static final String MANIFEST_MISSING = "MANIFEST_MISSING";

    /** The manifest was there but is not the format this platform wrote (truncated, edited, unknown kind). */
    public static final String MANIFEST_INVALID = "MANIFEST_INVALID";

    /** An artifact the manifest named could not be pulled. */
    public static final String PULL_FAILED = "PULL_FAILED";

    /** An artifact could not be pushed to the target (unknown root, missing directory, refused write). */
    public static final String PUSH_FAILED = "PUSH_FAILED";

    /** The pre script named by the release did not exit zero; nothing was pulled. */
    public static final String PRE_SCRIPT_FAILED = "PRE_SCRIPT_FAILED";

    /** The post script named by the release did not exit zero; the artifacts had already landed. */
    public static final String POST_SCRIPT_FAILED = "POST_SCRIPT_FAILED";

    /** The target agent has no live session, or lost it while an artifact was moving. */
    public static final String TARGET_UNREACHABLE = "TARGET_UNREACHABLE";

    /**
     * The target's current copy of a file could not be taken before the release overwrote it.
     *
     * <p>It is a failure of the release, not a warning: a release that overwrote a file it could not keep
     * has left the machine in a state nobody can take back, and the platform refuses to do that quietly.
     */
    public static final String CAPTURE_FAILED = "CAPTURE_FAILED";

    /**
     * The control plane's spool could not hold the backups this release would need.
     *
     * <p>The release is refused rather than continued without backups, because "the files went out and
     * nothing can bring them back" is the one outcome an operator cannot discover later.
     */
    public static final String SPOOL_INSUFFICIENT = "SPOOL_INSUFFICIENT";

    /** The orchestration itself failed in a way with no better code; the server log has the cause. */
    public static final String INTERNAL = "INTERNAL";

    /** The same ceiling the transfer and audit actor columns take. */
    public static final int MAX_REQUESTED_BY_CHARS = 64;

    /** A root id travels on the wire and names one configured root; the agent splits its spec on one character. */
    public static final int MAX_ROOT_CHARS = 64;

    /** The longest relative directory a release may name under a root. */
    public static final int MAX_TARGET_PATH_CHARS = 512;

    /** The column's width; the orchestrator clips what it learned from a failure into this. */
    public static final int MAX_DETAIL_CHARS = 256;

    /** The tallest code the platform writes; a reason is a word, not free text. */
    public static final int MAX_REASON_CHARS = 64;

    private static final String PATH_SEGMENT = "[^/]+";

    public BuildRelease {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(batchId, "batchId");
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(configId, "configId");
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(targetAgentId, "targetAgentId");
        rootId = requireRoot(rootId);
        targetPath = requireTargetPath(targetPath);
        requestedBy = requireRequestedBy(requestedBy);
        Objects.requireNonNull(requestedAt, "requestedAt");
        if (artifactCount < 0 || artifactCount > BuildArtifacts.MAX_ARTIFACTS) {
            throw new IllegalArgumentException(
                    "a release delivers 0 to " + BuildArtifacts.MAX_ARTIFACTS + " artifacts, got " + artifactCount);
        }
        if (artifactBytes < 0) {
            throw new IllegalArgumentException("delivered bytes cannot be negative, got " + artifactBytes);
        }
        if (status.isTerminal()) {
            if (finishedAt == null) {
                throw new IllegalArgumentException("a terminal release carries its finishing time");
            }
        } else {
            if (finishedAt != null) {
                throw new IllegalArgumentException("a running release has no finishing time");
            }
            if (failureReason != null || failureDetail != null) {
                throw new IllegalArgumentException("a running release carries no failure");
            }
            if (artifactCount != 0 || artifactBytes != 0) {
                throw new IllegalArgumentException("a running release has delivered nothing yet");
            }
        }
        if (failureReason != null) {
            if (status != BuildReleaseStatus.FAILED) {
                throw new IllegalArgumentException("only a failed release carries a reason, not " + status);
            }
            if (failureReason.isBlank() || failureReason.length() > MAX_REASON_CHARS) {
                throw new IllegalArgumentException("a release reason is a code of at most " + MAX_REASON_CHARS
                        + " characters, got '" + failureReason + "'");
            }
        }
        if (failureDetail != null) {
            if (status != BuildReleaseStatus.FAILED) {
                throw new IllegalArgumentException("only a failed release carries a detail, not " + status);
            }
            if (failureDetail.length() > MAX_DETAIL_CHARS) {
                throw new IllegalArgumentException("a release detail is at most " + MAX_DETAIL_CHARS
                        + " characters, got " + failureDetail.length());
            }
        }
    }

    public boolean isTerminal() {
        return status.isTerminal();
    }

    /**
     * One artifact's path under the release's target directory. The name is generated by the runner side
     * ({@link BuildArtifacts#artifactName}), never taken from a caller, so joining it here cannot introduce
     * a traversal the record did not already refuse.
     */
    public String targetPathOf(String artifactName) {
        return targetPath + "/" + artifactName;
    }

    private static String requireRoot(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("a release needs a file root id");
        }
        String trimmed = value.trim();
        if (trimmed.length() > MAX_ROOT_CHARS || hasControl(trimmed)) {
            throw new IllegalArgumentException("a root id is at most " + MAX_ROOT_CHARS
                    + " characters and free of control characters, got '" + value + "'");
        }
        return trimmed;
    }

    /**
     * A relative directory under the root. The rules are the agent's own ({@code FileRoots}): no absolute
     * path, no literal {@code ..}, no empty segment, no trailing slash. The directory itself is not
     * required to exist here - the agent decides that when the first push lands, and a pre script may be
     * what creates it.
     */
    private static String requireTargetPath(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("a release needs a target path");
        }
        String trimmed = value.trim();
        if (trimmed.length() > MAX_TARGET_PATH_CHARS) {
            throw new IllegalArgumentException(
                    "a target path is at most " + MAX_TARGET_PATH_CHARS + " characters, got " + trimmed.length());
        }
        if (hasControl(trimmed)) {
            throw new IllegalArgumentException("a target path may not contain control characters");
        }
        String text = trimmed.replace('\\', '/');
        if (text.startsWith("/") || text.matches("^[A-Za-z]:.*")) {
            throw new IllegalArgumentException("a target path is relative to a root, got '" + value + "'");
        }
        if (text.endsWith("/")) {
            throw new IllegalArgumentException(
                    "a target path names a directory without a trailing slash, got '" + value + "'");
        }
        for (String segment : text.split("/")) {
            if (segment.isEmpty() || ".".equals(segment)) {
                // "." segments are dropped by the agent's own reading; refusing them here keeps the stored row
                // the same string the wire will carry.
                throw new IllegalArgumentException(
                        "a target path has no empty segments or '.' entries, got '" + value + "'");
            }
            if ("..".equals(segment)) {
                throw new IllegalArgumentException("a target path may not climb out of its root, got '" + value + "'");
            }
        }
        if (!text.matches(PATH_SEGMENT + "(/" + PATH_SEGMENT + ")*")) {
            throw new IllegalArgumentException("a target path is made of non-empty segments, got '" + value + "'");
        }
        return text;
    }

    private static String requireRequestedBy(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("a release names the operator who asked for it");
        }
        if (value.length() > MAX_REQUESTED_BY_CHARS) {
            throw new IllegalArgumentException(
                    "requestedBy is at most " + MAX_REQUESTED_BY_CHARS + " characters, got " + value.length());
        }
        return value;
    }

    private static boolean hasControl(String value) {
        for (int index = 0; index < value.length(); index++) {
            if (Character.isISOControl(value.charAt(index))) {
                return true;
            }
        }
        return false;
    }
}
