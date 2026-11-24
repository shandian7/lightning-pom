package com.lightningpom.core.build;

import com.lightningpom.core.TenantId;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One release request: a succeeded run, a list of targets, and the shared scripts that guard every landing.
 *
 * <p>This is the row the console lists and the row a retry or a rollback is aimed at. The per-target facts live
 * on {@link BuildRelease} rows with the same {@code id} in their {@code batchId}; this record owns only what is
 * shared and what is aggregated, so "success X / failure Y" is answerable without reading every target.
 *
 * <p>The counts are written when the fan-out ends, not while it runs: {@code RUNNING} carries zeroes and no
 * failure, exactly like the single-target row did. A terminal batch accounts for every target: its successes
 * and genuine failures add up to {@code targetCount}, and the gap - if any - is the targets an operator
 * cancelled. The gap is not a failure count, so "success X / failure Y" stays the truth the console shows.
 *
 * <p>{@code failureReason} is a platform code and is carried only by a {@code FAILED} batch. A partial batch has
 * no single reason - each failed target row has its own - and the console branches on the counts instead.
 *
 * <p>The driver reads the batch's cancel flag from the store at each step boundary; a cancelled target is
 * terminal evidence with its own delivered counts. The flag is an intent, not a count, so it is not a field
 * here - this record is the aggregate that was written, never the question of what should happen next.
 */
public record BuildReleaseBatch(
        UUID id,
        TenantId tenant,
        UUID configId,
        UUID runId,
        BuildReleaseBatchStatus status,
        int targetCount,
        int succeededCount,
        int failedCount,
        UUID preScriptId,
        UUID postScriptId,
        String requestedBy,
        Instant requestedAt,
        Instant finishedAt,
        int artifactCount,
        long artifactBytes,
        String failureReason,
        String failureDetail) {

    /** The platform's code for "every target failed"; the per-target codes stay on the target rows. */
    public static final String TARGETS_FAILED = "TARGETS_FAILED";

    /** A batch larger than this is a typo or an attempt to use the platform as a broadcast bus. */
    public static final int MAX_TARGETS = 100;

    /** The same ceiling the transfer and audit actor columns take. */
    public static final int MAX_REQUESTED_BY_CHARS = 64;

    /** The reason and detail widths match the columns and {@link BuildRelease}'s. */
    public static final int MAX_REASON_CHARS = 64;

    public static final int MAX_DETAIL_CHARS = 256;

    public BuildReleaseBatch {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(configId, "configId");
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(status, "status");
        requestedBy = requireRequestedBy(requestedBy);
        Objects.requireNonNull(requestedAt, "requestedAt");
        if (targetCount < 1 || targetCount > MAX_TARGETS) {
            throw new IllegalArgumentException("a release has 1 to " + MAX_TARGETS + " targets, got " + targetCount);
        }
        if (succeededCount < 0 || failedCount < 0) {
            throw new IllegalArgumentException("release counts cannot be negative");
        }
        if (artifactCount < 0 || artifactBytes < 0) {
            throw new IllegalArgumentException("a release cannot deliver a negative amount");
        }
        if (status.isTerminal()) {
            if (finishedAt == null) {
                throw new IllegalArgumentException("a terminal release carries its finishing time");
            }
            int accounted = succeededCount + failedCount;
            if (accounted > targetCount) {
                throw new IllegalArgumentException("a terminal release cannot account for more targets than it has: "
                        + succeededCount + " + " + failedCount + " > " + targetCount);
            }
            int cancelled = targetCount - accounted;
            switch (status) {
                case SUCCEEDED -> {
                    if (succeededCount != targetCount || failedCount != 0 || cancelled != 0) {
                        throw new IllegalArgumentException("a succeeded release has every target succeeded");
                    }
                    if (failureReason != null || failureDetail != null) {
                        throw new IllegalArgumentException("a succeeded release carries no failure");
                    }
                }
                case PARTIAL -> {
                    if (succeededCount == 0 || failedCount + cancelled == 0) {
                        throw new IllegalArgumentException(
                                "a partial release has at least one success and one target that did not succeed");
                    }
                    if (failureReason != null || failureDetail != null) {
                        throw new IllegalArgumentException("a partial release has no single reason; its targets do");
                    }
                }
                case FAILED -> {
                    if (succeededCount != 0 || failedCount != targetCount) {
                        throw new IllegalArgumentException("a failed release has every target failed");
                    }
                    if (failureReason == null) {
                        throw new IllegalArgumentException("a failed release names its reason");
                    }
                }
                case CANCELLED -> {
                    if (succeededCount != 0 || cancelled == 0) {
                        throw new IllegalArgumentException(
                                "a cancelled release stopped before any target succeeded and cancelled at least one");
                    }
                    if (failureReason != null || failureDetail != null) {
                        throw new IllegalArgumentException("a cancelled release carries no failure of its own");
                    }
                }
            }
        } else {
            if (finishedAt != null) {
                throw new IllegalArgumentException("a running release has no finishing time");
            }
            if (succeededCount != 0 || failedCount != 0 || artifactCount != 0 || artifactBytes != 0) {
                throw new IllegalArgumentException("a running release has delivered nothing yet");
            }
            if (failureReason != null || failureDetail != null) {
                throw new IllegalArgumentException("a running release carries no failure");
            }
        }
        if (failureReason != null) {
            if (failureReason.isBlank() || failureReason.length() > MAX_REASON_CHARS) {
                throw new IllegalArgumentException("a release reason is a code of at most " + MAX_REASON_CHARS
                        + " characters, got '" + failureReason + "'");
            }
        }
        if (failureDetail != null && failureDetail.length() > MAX_DETAIL_CHARS) {
            throw new IllegalArgumentException(
                    "a release detail is at most " + MAX_DETAIL_CHARS + " characters, got " + failureDetail.length());
        }
    }

    public boolean isTerminal() {
        return status.isTerminal();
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
}
