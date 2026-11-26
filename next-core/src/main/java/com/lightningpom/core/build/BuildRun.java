package com.lightningpom.core.build;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One attempt to build one configuration on one runner.
 *
 * <p>The run is addressed by its own id on the wire: {@code requestId} of {@code BUILD_OPEN} is this id's
 * text, so every chunk and the end frame the runner sends can be attributed without a second identifier.
 * {@code buildNo} is the tenant-visible counter per configuration - it is also the directory name on the
 * runner, so it is allocated before the frame is sent and never reused.
 *
 * <p>{@code exitCode} is the command's own code; {@code failureReason} is one of the platform's codes
 * ({@code BUSY}, {@code TIMED_OUT}, {@code GIT_FAILED}, {@code RUNNER_LOST}, ...). The two never appear
 * together, the same rule the end frame carries. {@code logTruncated} is the runner's admission that the
 * transcript it sent is not everything the command printed.
 *
 * <p>{@code commitSha} is the HEAD the clone landed on, when a clone completed. It is what the next automatic
 * start compares against when the configuration asks to build only changed heads, so the row that says
 * "already built" and the row that says "built it" both name the same commit.
 *
 * <p>The shape is checked here rather than trusted from the adapter: a row claiming a terminal state with no
 * finishing time, or an exit code on a cancelled run, is a row nobody can read an answer from.
 */
public record BuildRun(
        UUID id,
        TenantId tenant,
        UUID configId,
        long buildNo,
        BuildRunStatus status,
        AgentId runnerId,
        String requestedBy,
        Instant requestedAt,
        Instant startedAt,
        Instant finishedAt,
        Integer exitCode,
        String failureReason,
        boolean logTruncated,
        String commitSha,
        String sourceRevision,
        Instant cancelRequestedAt,
        Instant cancelDeadlineAt,
        String cancelAckToken,
        Instant cancelAckAt,
        String cancelAckResult) {

    /** The pre-cancellation-ACK shape retained for existing callers and fixtures. */
    public BuildRun(
            UUID id,
            TenantId tenant,
            UUID configId,
            long buildNo,
            BuildRunStatus status,
            AgentId runnerId,
            String requestedBy,
            Instant requestedAt,
            Instant startedAt,
            Instant finishedAt,
            Integer exitCode,
            String failureReason,
            boolean logTruncated,
            String commitSha,
            String sourceRevision) {
        this(
                id,
                tenant,
                configId,
                buildNo,
                status,
                runnerId,
                requestedBy,
                requestedAt,
                startedAt,
                finishedAt,
                exitCode,
                failureReason,
                logTruncated,
                commitSha,
                sourceRevision,
                null,
                null,
                null,
                null,
                null);
    }

    /** The pre-M13b-3 shape: a git row with no source revision. */
    public BuildRun(
            UUID id,
            TenantId tenant,
            UUID configId,
            long buildNo,
            BuildRunStatus status,
            AgentId runnerId,
            String requestedBy,
            Instant requestedAt,
            Instant startedAt,
            Instant finishedAt,
            Integer exitCode,
            String failureReason,
            boolean logTruncated,
            String commitSha) {
        this(
                id,
                tenant,
                configId,
                buildNo,
                status,
                runnerId,
                requestedBy,
                requestedAt,
                startedAt,
                finishedAt,
                exitCode,
                failureReason,
                logTruncated,
                commitSha,
                null);
    }

    /** The pre-M7-7 shape: a run that names no commit or revision. */
    public BuildRun(
            UUID id,
            TenantId tenant,
            UUID configId,
            long buildNo,
            BuildRunStatus status,
            AgentId runnerId,
            String requestedBy,
            Instant requestedAt,
            Instant startedAt,
            Instant finishedAt,
            Integer exitCode,
            String failureReason,
            boolean logTruncated) {
        this(
                id,
                tenant,
                configId,
                buildNo,
                status,
                runnerId,
                requestedBy,
                requestedAt,
                startedAt,
                finishedAt,
                exitCode,
                failureReason,
                logTruncated,
                null,
                null);
    }

    /** The same ceiling the audit chain's actor column has. */
    public static final int MAX_REQUESTED_BY_CHARS = 64;

    /** One SHA-1 or SHA-256 object name, lower case as git prints it. */
    public static final String COMMIT_SHAPE = "[0-9a-f]{40}|[0-9a-f]{64}";

    /** The platform's own reason for a run whose runner session ended while it was running. */
    public static final String RUNNER_LOST = "RUNNER_LOST";

    /** The platform's reason when the open frame could not be handed to the machine at all. */
    public static final String RUNNER_UNREACHABLE = "RUNNER_UNREACHABLE";

    /** The platform's reason when a cancellation was not confirmed before its deadline. */
    public static final String CANCEL_TIMEOUT = "CANCEL_TIMEOUT";

    public BuildRun {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(configId, "configId");
        if (buildNo < 1) {
            throw new IllegalArgumentException("buildNo must be at least 1, got " + buildNo);
        }
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(runnerId, "runnerId");
        Objects.requireNonNull(requestedBy, "requestedBy");
        if (requestedBy.length() > MAX_REQUESTED_BY_CHARS) {
            throw new IllegalArgumentException(
                    "requestedBy is at most " + MAX_REQUESTED_BY_CHARS + " characters, got " + requestedBy.length());
        }
        Objects.requireNonNull(requestedAt, "requestedAt");
        if (status == BuildRunStatus.QUEUED) {
            if (startedAt != null || finishedAt != null) {
                throw new IllegalArgumentException("a queued run has neither a start nor a finish");
            }
        } else if (status == BuildRunStatus.RUNNING) {
            if (startedAt == null || finishedAt != null) {
                throw new IllegalArgumentException("a running run has a start and no finish");
            }
        } else if (finishedAt == null) {
            throw new IllegalArgumentException("a terminal run carries its finishing time");
        }
        if (exitCode != null && status != BuildRunStatus.SUCCEEDED && status != BuildRunStatus.FAILED) {
            throw new IllegalArgumentException("only a succeeded or failed run carries an exit code, not " + status);
        }
        if (failureReason != null && status != BuildRunStatus.FAILED) {
            throw new IllegalArgumentException("only a failed run carries a platform reason, not " + status);
        }
        if (failureReason != null && failureReason.isBlank()) {
            throw new IllegalArgumentException("a platform reason is a code, not an empty string");
        }
        if (commitSha != null && !commitSha.matches(COMMIT_SHAPE)) {
            throw new IllegalArgumentException(
                    "commitSha is a lower-case SHA-1 or SHA-256 object name, got '" + commitSha + "'");
        }
        if (cancelRequestedAt != null
                && (cancelDeadlineAt == null || cancelAckToken == null || cancelAckToken.isBlank())) {
            throw new IllegalArgumentException("a cancellation request carries its deadline and ack token");
        }
        if (cancelAckAt != null && (cancelAckResult == null || cancelAckResult.isBlank())) {
            throw new IllegalArgumentException("a cancellation acknowledgement carries its result");
        }
        if (sourceRevision != null && !sourceRevision.matches("[0-9]{1,18}")) {
            throw new IllegalArgumentException(
                    "sourceRevision is a decimal SVN revision, got '" + sourceRevision + "'");
        }
        if (status == BuildRunStatus.UP_TO_DATE && commitSha == null && sourceRevision == null) {
            throw new IllegalArgumentException("an up-to-date run names the commit or revision it found already built");
        }
    }

    public boolean isTerminal() {
        return status.isTerminal();
    }

    /** The workspace segment pair the runner turns into a directory; the frame carries the same two values. */
    public String workspace() {
        return configId + "/" + buildNo;
    }
}
