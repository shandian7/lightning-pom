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
 * One operator's attempt to take a release's files back: which release, which targets, and how it ended.
 *
 * <p>This is a row of its own rather than a column on the release, because a release can be rolled back
 * more than once over its life - the first rollback may have failed on one machine - and because the
 * release's own terminal describes the forward action and must not be rewritten by a later one.
 *
 * <p>The counts are written when the rollback ends, exactly as a release's are. While it runs, the captured
 * file rows are the progress there is.
 */
public record BuildReleaseRollback(
        UUID id,
        TenantId tenant,
        UUID batchId,
        BuildReleaseRollbackStatus status,
        int targetCount,
        int succeededCount,
        int failedCount,
        String requestedBy,
        Instant requestedAt,
        Instant finishedAt,
        String failureReason,
        String failureDetail) {

    /** The same ceiling the release's own actor column takes. */
    public static final int MAX_REQUESTED_BY_CHARS = 64;

    public static final int MAX_REASON_CHARS = 64;

    public static final int MAX_DETAIL_CHARS = 256;

    public BuildReleaseRollback {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(tenant, "tenant");
        Objects.requireNonNull(batchId, "batchId");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(requestedAt, "requestedAt");
        requestedBy = requireRequestedBy(requestedBy);
        if (targetCount < 1) {
            throw new IllegalArgumentException("a rollback has at least one target, got " + targetCount);
        }
        if (succeededCount < 0 || failedCount < 0) {
            throw new IllegalArgumentException("rollback counts cannot be negative");
        }
        if (status.isTerminal()) {
            if (finishedAt == null) {
                throw new IllegalArgumentException("a finished rollback carries its finishing time");
            }
            if (succeededCount + failedCount != targetCount) {
                throw new IllegalArgumentException("a finished rollback accounts for every target: " + succeededCount
                        + " + " + failedCount + " != " + targetCount);
            }
            switch (status) {
                case SUCCEEDED -> {
                    if (failedCount != 0) {
                        throw new IllegalArgumentException("a succeeded rollback has no failed target");
                    }
                }
                case FAILED -> {
                    if (succeededCount != 0) {
                        throw new IllegalArgumentException("a failed rollback has no succeeded target");
                    }
                }
                case PARTIAL -> {
                    if (succeededCount == 0 || failedCount == 0) {
                        throw new IllegalArgumentException("a partial rollback has both a success and a failure");
                    }
                }
                default -> throw new IllegalArgumentException("unexpected rollback status " + status);
            }
        } else {
            if (finishedAt != null) {
                throw new IllegalArgumentException("a running rollback has no finishing time");
            }
            if (succeededCount != 0 || failedCount != 0) {
                throw new IllegalArgumentException("a running rollback has not finished any target yet");
            }
        }
    }

    public boolean isTerminal() {
        return status.isTerminal();
    }

    private static String requireRequestedBy(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("a rollback names the operator who asked for it");
        }
        if (value.length() > MAX_REQUESTED_BY_CHARS) {
            throw new IllegalArgumentException(
                    "requestedBy is at most " + MAX_REQUESTED_BY_CHARS + " characters, got " + value.length());
        }
        return value;
    }
}
