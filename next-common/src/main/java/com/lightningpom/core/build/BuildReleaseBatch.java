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
 *
 * <p>The 17 flat components are grouped into identity, counts, request and outcome; old accessors delegate.
 */
@SuppressWarnings("PMD.ExcessiveParameterList")
public record BuildReleaseBatch(
        ReleaseBatchIdentity identity,
        ReleaseBatchCounts counts,
        ReleaseBatchRequest request,
        ReleaseBatchOutcome outcome) {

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
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(counts, "counts");
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(outcome, "outcome");
        Objects.requireNonNull(identity.id(), "id");
        Objects.requireNonNull(identity.tenant(), "tenant");
        Objects.requireNonNull(identity.configId(), "configId");
        Objects.requireNonNull(identity.runId(), "runId");
        Objects.requireNonNull(identity.status(), "status");
        request = new ReleaseBatchRequest(
                request.preScriptId(),
                request.postScriptId(),
                requireRequestedBy(request.requestedBy()),
                request.requestedAt());
        Objects.requireNonNull(request.requestedAt(), "requestedAt");
        if (counts.targetCount() < 1 || counts.targetCount() > MAX_TARGETS) {
            throw new IllegalArgumentException(
                    "a release has 1 to " + MAX_TARGETS + " targets, got " + counts.targetCount());
        }
        if (counts.succeededCount() < 0 || counts.failedCount() < 0) {
            throw new IllegalArgumentException("release counts cannot be negative");
        }
        if (outcome.artifactCount() < 0 || outcome.artifactBytes() < 0) {
            throw new IllegalArgumentException("a release cannot deliver a negative amount");
        }
        if (identity.status().isTerminal()) {
            if (outcome.finishedAt() == null) {
                throw new IllegalArgumentException("a terminal release carries its finishing time");
            }
            int accounted = counts.succeededCount() + counts.failedCount();
            if (accounted > counts.targetCount()) {
                throw new IllegalArgumentException("a terminal release cannot account for more targets than it has: "
                        + counts.succeededCount() + " + " + counts.failedCount() + " > " + counts.targetCount());
            }
            int cancelled = counts.targetCount() - accounted;
            switch (identity.status()) {
                case SUCCEEDED -> {
                    if (counts.succeededCount() != counts.targetCount()
                            || counts.failedCount() != 0
                            || cancelled != 0) {
                        throw new IllegalArgumentException("a succeeded release has every target succeeded");
                    }
                    if (outcome.failureReason() != null || outcome.failureDetail() != null) {
                        throw new IllegalArgumentException("a succeeded release carries no failure");
                    }
                }
                case PARTIAL -> {
                    if (counts.succeededCount() == 0 || counts.failedCount() + cancelled == 0) {
                        throw new IllegalArgumentException(
                                "a partial release has at least one success and one target that did not succeed");
                    }
                    if (outcome.failureReason() != null || outcome.failureDetail() != null) {
                        throw new IllegalArgumentException("a partial release has no single reason; its targets do");
                    }
                }
                case FAILED -> {
                    if (counts.succeededCount() != 0 || counts.failedCount() != counts.targetCount()) {
                        throw new IllegalArgumentException("a failed release has every target failed");
                    }
                    if (outcome.failureReason() == null) {
                        throw new IllegalArgumentException("a failed release names its reason");
                    }
                }
                case CANCELLED -> {
                    if (counts.succeededCount() != 0 || cancelled == 0) {
                        throw new IllegalArgumentException(
                                "a cancelled release stopped before any target succeeded and cancelled at least one");
                    }
                    if (outcome.failureReason() != null || outcome.failureDetail() != null) {
                        throw new IllegalArgumentException("a cancelled release carries no failure of its own");
                    }
                }
            }
        } else {
            if (outcome.finishedAt() != null) {
                throw new IllegalArgumentException("a running release has no finishing time");
            }
            if (counts.succeededCount() != 0
                    || counts.failedCount() != 0
                    || outcome.artifactCount() != 0
                    || outcome.artifactBytes() != 0) {
                throw new IllegalArgumentException("a running release has delivered nothing yet");
            }
            if (outcome.failureReason() != null || outcome.failureDetail() != null) {
                throw new IllegalArgumentException("a running release carries no failure");
            }
        }
        if (outcome.failureReason() != null) {
            if (outcome.failureReason().isBlank() || outcome.failureReason().length() > MAX_REASON_CHARS) {
                throw new IllegalArgumentException("a release reason is a code of at most " + MAX_REASON_CHARS
                        + " characters, got '" + outcome.failureReason() + "'");
            }
        }
        if (outcome.failureDetail() != null && outcome.failureDetail().length() > MAX_DETAIL_CHARS) {
            throw new IllegalArgumentException("a release detail is at most " + MAX_DETAIL_CHARS + " characters, got "
                    + outcome.failureDetail().length());
        }
    }

    public BuildReleaseBatch(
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
        this(
                new ReleaseBatchIdentity(id, tenant, configId, runId, status),
                new ReleaseBatchCounts(targetCount, succeededCount, failedCount),
                new ReleaseBatchRequest(preScriptId, postScriptId, requestedBy, requestedAt),
                new ReleaseBatchOutcome(artifactCount, artifactBytes, failureReason, failureDetail, finishedAt));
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

    public UUID runId() {
        return identity.runId();
    }

    public BuildReleaseBatchStatus status() {
        return identity.status();
    }

    public int targetCount() {
        return counts.targetCount();
    }

    public int succeededCount() {
        return counts.succeededCount();
    }

    public int failedCount() {
        return counts.failedCount();
    }

    public UUID preScriptId() {
        return request.preScriptId();
    }

    public UUID postScriptId() {
        return request.postScriptId();
    }

    public String requestedBy() {
        return request.requestedBy();
    }

    public Instant requestedAt() {
        return request.requestedAt();
    }

    public Instant finishedAt() {
        return outcome.finishedAt();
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
