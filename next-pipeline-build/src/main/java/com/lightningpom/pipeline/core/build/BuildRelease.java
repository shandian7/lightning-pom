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
package com.lightningpom.pipeline.core.build;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildArtifacts;
import com.lightningpom.core.build.BuildReleaseAudit;
import com.lightningpom.core.build.BuildReleaseIdentity;
import com.lightningpom.core.build.BuildReleaseOutcome;
import com.lightningpom.core.build.BuildReleasePlacement;
import com.lightningpom.core.build.BuildReleaseStatus;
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
 *
 * <p>The 20 flat components are grouped into identity, placement, outcome and audit; old accessors delegate.
 */
@SuppressWarnings("PMD.ExcessiveParameterList")
public record BuildRelease(
        BuildReleaseIdentity identity,
        BuildReleasePlacement placement,
        BuildReleaseOutcome outcome,
        BuildReleaseAudit audit) {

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
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(placement, "placement");
        Objects.requireNonNull(outcome, "outcome");
        Objects.requireNonNull(audit, "audit");
        Objects.requireNonNull(identity.id(), "id");
        Objects.requireNonNull(identity.batchId(), "batchId");
        Objects.requireNonNull(identity.tenant(), "tenant");
        Objects.requireNonNull(identity.configId(), "configId");
        Objects.requireNonNull(identity.runId(), "runId");
        Objects.requireNonNull(identity.status(), "status");
        Objects.requireNonNull(placement.targetAgentId(), "targetAgentId");
        placement = new BuildReleasePlacement(
                placement.targetAgentId(),
                requireRoot(placement.rootId()),
                requireTargetPath(placement.targetPath()),
                placement.replaceExisting(),
                placement.preScriptId(),
                placement.postScriptId());
        audit = new BuildReleaseAudit(
                requireRequestedBy(audit.requestedBy()), audit.requestedAt(), audit.startedAt(), audit.finishedAt());
        Objects.requireNonNull(audit.requestedAt(), "requestedAt");
        if (outcome.artifactCount() < 0 || outcome.artifactCount() > BuildArtifacts.MAX_ARTIFACTS) {
            throw new IllegalArgumentException("a release delivers 0 to " + BuildArtifacts.MAX_ARTIFACTS
                    + " artifacts, got " + outcome.artifactCount());
        }
        if (outcome.artifactBytes() < 0) {
            throw new IllegalArgumentException("delivered bytes cannot be negative, got " + outcome.artifactBytes());
        }
        if (identity.status().isTerminal()) {
            if (audit.finishedAt() == null) {
                throw new IllegalArgumentException("a terminal release carries its finishing time");
            }
        } else {
            if (audit.finishedAt() != null) {
                throw new IllegalArgumentException("a running release has no finishing time");
            }
            if (outcome.failureReason() != null || outcome.failureDetail() != null) {
                throw new IllegalArgumentException("a running release carries no failure");
            }
            if (outcome.artifactCount() != 0 || outcome.artifactBytes() != 0) {
                throw new IllegalArgumentException("a running release has delivered nothing yet");
            }
        }
        if (outcome.failureReason() != null) {
            if (identity.status() != BuildReleaseStatus.FAILED) {
                throw new IllegalArgumentException("only a failed release carries a reason, not " + identity.status());
            }
            if (outcome.failureReason().isBlank() || outcome.failureReason().length() > MAX_REASON_CHARS) {
                throw new IllegalArgumentException("a release reason is a code of at most " + MAX_REASON_CHARS
                        + " characters, got '" + outcome.failureReason() + "'");
            }
        }
        if (outcome.failureDetail() != null) {
            if (identity.status() != BuildReleaseStatus.FAILED) {
                throw new IllegalArgumentException("only a failed release carries a detail, not " + identity.status());
            }
            if (outcome.failureDetail().length() > MAX_DETAIL_CHARS) {
                throw new IllegalArgumentException("a release detail is at most " + MAX_DETAIL_CHARS
                        + " characters, got " + outcome.failureDetail().length());
            }
        }
    }

    public BuildRelease(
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
        this(
                new BuildReleaseIdentity(id, batchId, tenant, configId, runId, status),
                new BuildReleasePlacement(
                        targetAgentId, rootId, targetPath, replaceExisting, preScriptId, postScriptId),
                new BuildReleaseOutcome(artifactCount, artifactBytes, failureReason, failureDetail),
                new BuildReleaseAudit(requestedBy, requestedAt, startedAt, finishedAt));
    }

    public UUID id() {
        return identity.id();
    }

    public UUID batchId() {
        return identity.batchId();
    }

    public TenantId tenant() {
        return identity.tenant();
    }

    public UUID configId() {
        return identity.configId();
    }

    public UUID runId() {
        return identity.runId();
    }

    public BuildReleaseStatus status() {
        return identity.status();
    }

    public AgentId targetAgentId() {
        return placement.targetAgentId();
    }

    public String rootId() {
        return placement.rootId();
    }

    public String targetPath() {
        return placement.targetPath();
    }

    public boolean replaceExisting() {
        return placement.replaceExisting();
    }

    public UUID preScriptId() {
        return placement.preScriptId();
    }

    public UUID postScriptId() {
        return placement.postScriptId();
    }

    public String requestedBy() {
        return audit.requestedBy();
    }

    public Instant requestedAt() {
        return audit.requestedAt();
    }

    public Instant startedAt() {
        return audit.startedAt();
    }

    public Instant finishedAt() {
        return audit.finishedAt();
    }

    public int artifactCount() {
        return outcome.artifactCount();
    }

    public long artifactBytes() {
        return outcome.artifactBytes();
    }

    public String failureReason() {
        return outcome.failureReason();
    }

    public String failureDetail() {
        return outcome.failureDetail();
    }

    public boolean isTerminal() {
        return identity.status().isTerminal();
    }

    /**
     * One artifact's path under the release's target directory. The name is generated by the runner side
     * ({@link BuildArtifacts#artifactName}), never taken from a caller, so joining it here cannot introduce
     * a traversal the record did not already refuse.
     */
    public String targetPathOf(String artifactName) {
        return targetPath() + "/" + artifactName;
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
        String trimmed = requireTrimmedTargetPath(value);
        String text = trimmed.replace('\\', '/');
        if (isAbsolutePath(text)) {
            throw new IllegalArgumentException("a target path is relative to a root, got '" + value + "'");
        }
        if (text.endsWith("/")) {
            throw new IllegalArgumentException(
                    "a target path names a directory without a trailing slash, got '" + value + "'");
        }
        checkSegments(text, value);
        if (!text.matches(PATH_SEGMENT + "(/" + PATH_SEGMENT + ")*")) {
            throw new IllegalArgumentException("a target path is made of non-empty segments, got '" + value + "'");
        }
        return text;
    }

    private static String requireTrimmedTargetPath(String value) {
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
        return trimmed;
    }

    private static boolean isAbsolutePath(String text) {
        return text.startsWith("/") || text.matches("^[A-Za-z]:.*");
    }

    private static void checkSegments(String text, String value) {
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
