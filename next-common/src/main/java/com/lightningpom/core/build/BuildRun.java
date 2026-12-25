/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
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
 * "already built" and the one that says "built it" both name the same commit.
 *
 * <p>The shape is checked here rather than trusted from the adapter: a row claiming a terminal state with no
 * finishing time, or an exit code on a cancelled run, is a row nobody can read an answer from.
 *
 * <p>The 20 flat components are grouped into identity, request, outcome and cancel; old accessors delegate.
 */
@SuppressWarnings("PMD.ExcessiveParameterList")
public record BuildRun(
        BuildRunIdentity identity, BuildRunRequest request, BuildRunOutcome outcome, BuildRunCancel cancel) {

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

    /** The older shape: a git row with no source revision. */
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

    /** The older shape: a run that names no commit or revision. */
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
            String sourceRevision,
            Instant cancelRequestedAt,
            Instant cancelDeadlineAt,
            String cancelAckToken,
            Instant cancelAckAt,
            String cancelAckResult) {
        this(
                new BuildRunIdentity(id, tenant, configId, buildNo, status, runnerId),
                new BuildRunRequest(requestedBy, requestedAt, startedAt, finishedAt),
                new BuildRunOutcome(exitCode, failureReason, logTruncated, commitSha, sourceRevision),
                new BuildRunCancel(cancelRequestedAt, cancelDeadlineAt, cancelAckToken, cancelAckAt, cancelAckResult));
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
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(outcome, "outcome");
        Objects.requireNonNull(cancel, "cancel");
        Objects.requireNonNull(identity.id(), "id");
        Objects.requireNonNull(identity.tenant(), "tenant");
        Objects.requireNonNull(identity.configId(), "configId");
        if (identity.buildNo() < 1) {
            throw new IllegalArgumentException("buildNo must be at least 1, got " + identity.buildNo());
        }
        Objects.requireNonNull(identity.status(), "status");
        Objects.requireNonNull(identity.runnerId(), "runnerId");
        Objects.requireNonNull(request.requestedBy(), "requestedBy");
        if (request.requestedBy().length() > MAX_REQUESTED_BY_CHARS) {
            throw new IllegalArgumentException("requestedBy is at most " + MAX_REQUESTED_BY_CHARS + " characters, got "
                    + request.requestedBy().length());
        }
        Objects.requireNonNull(request.requestedAt(), "requestedAt");
        if (identity.status() == BuildRunStatus.QUEUED) {
            if (request.startedAt() != null || request.finishedAt() != null) {
                throw new IllegalArgumentException("a queued run has neither a start nor a finish");
            }
        } else if (identity.status() == BuildRunStatus.RUNNING) {
            if (request.startedAt() == null || request.finishedAt() != null) {
                throw new IllegalArgumentException("a running run has a start and no finish");
            }
        } else if (request.finishedAt() == null) {
            throw new IllegalArgumentException("a terminal run carries its finishing time");
        }
        if (outcome.exitCode() != null
                && identity.status() != BuildRunStatus.SUCCEEDED
                && identity.status() != BuildRunStatus.FAILED) {
            throw new IllegalArgumentException(
                    "only a succeeded or failed run carries an exit code, not " + identity.status());
        }
        if (outcome.failureReason() != null && identity.status() != BuildRunStatus.FAILED) {
            throw new IllegalArgumentException("only a failed run carries a platform reason, not " + identity.status());
        }
        if (outcome.failureReason() != null && outcome.failureReason().isBlank()) {
            throw new IllegalArgumentException("a platform reason is a code, not an empty string");
        }
        if (outcome.commitSha() != null && !outcome.commitSha().matches(COMMIT_SHAPE)) {
            throw new IllegalArgumentException(
                    "commitSha is a lower-case SHA-1 or SHA-256 object name, got '" + outcome.commitSha() + "'");
        }
        if (cancel.cancelRequestedAt() != null
                && (cancel.cancelDeadlineAt() == null
                        || cancel.cancelAckToken() == null
                        || cancel.cancelAckToken().isBlank())) {
            throw new IllegalArgumentException("a cancellation request carries its deadline and ack token");
        }
        if (cancel.cancelAckAt() != null
                && (cancel.cancelAckResult() == null || cancel.cancelAckResult().isBlank())) {
            throw new IllegalArgumentException("a cancellation acknowledgement carries its result");
        }
        if (outcome.sourceRevision() != null && !outcome.sourceRevision().matches("[0-9]{1,18}")) {
            throw new IllegalArgumentException(
                    "sourceRevision is a decimal SVN revision, got '" + outcome.sourceRevision() + "'");
        }
        if (identity.status() == BuildRunStatus.UP_TO_DATE
                && outcome.commitSha() == null
                && outcome.sourceRevision() == null) {
            throw new IllegalArgumentException("an up-to-date run names the commit or revision it found already built");
        }
    }

    public UUID id() {
        return identity.id();
    }

    public TenantId tenant() {
        return identity.tenant();
    }

    public UUID configId() {
        return identity.configId();
    }

    public long buildNo() {
        return identity.buildNo();
    }

    public BuildRunStatus status() {
        return identity.status();
    }

    public AgentId runnerId() {
        return identity.runnerId();
    }

    public String requestedBy() {
        return request.requestedBy();
    }

    public Instant requestedAt() {
        return request.requestedAt();
    }

    public Instant startedAt() {
        return request.startedAt();
    }

    public Instant finishedAt() {
        return request.finishedAt();
    }

    public Integer exitCode() {
        return outcome.exitCode();
    }

    public String failureReason() {
        return outcome.failureReason();
    }

    public boolean logTruncated() {
        return outcome.logTruncated();
    }

    public String commitSha() {
        return outcome.commitSha();
    }

    public String sourceRevision() {
        return outcome.sourceRevision();
    }

    public Instant cancelRequestedAt() {
        return cancel.cancelRequestedAt();
    }

    public Instant cancelDeadlineAt() {
        return cancel.cancelDeadlineAt();
    }

    public String cancelAckToken() {
        return cancel.cancelAckToken();
    }

    public Instant cancelAckAt() {
        return cancel.cancelAckAt();
    }

    public String cancelAckResult() {
        return cancel.cancelAckResult();
    }

    public boolean isTerminal() {
        return identity.status().isTerminal();
    }

    /** The workspace segment pair the runner turns into a directory; the frame carries the same two values. */
    public String workspace() {
        return configId() + "/" + buildNo();
    }
}
