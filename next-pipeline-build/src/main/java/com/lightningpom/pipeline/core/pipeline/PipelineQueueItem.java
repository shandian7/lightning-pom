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
package com.lightningpom.pipeline.core.pipeline;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One run/stage waiting for a concurrency slot.
 *
 * <p>The 15 flat components are grouped into subject, priority, claim and timing; old accessor names delegate.
 */
@SuppressWarnings("PMD.ExcessiveParameterList")
public record PipelineQueueItem(
        QueueSubject subject, QueuePriority queuePriority, QueueClaim claim, QueueTiming timing) {

    public enum SubjectType {
        RUN,
        STAGE
    }

    public enum State {
        WAITING,
        CLAIMED,
        ADMITTED,
        EXPIRED,
        CANCELLED
    }

    public PipelineQueueItem {
        Objects.requireNonNull(subject, "subject");
        Objects.requireNonNull(queuePriority, "priority");
        Objects.requireNonNull(claim, "claim");
        Objects.requireNonNull(timing, "timing");
        if (subject.subjectType() == null || subject.subjectId() == null || subject.runId() == null) {
            throw new IllegalArgumentException("queue subject and run are required");
        }
        if (subject.subjectType() == SubjectType.RUN && subject.stageRunId() != null) {
            throw new IllegalArgumentException("a run queue item cannot name a stage");
        }
        if (subject.subjectType() == SubjectType.STAGE && subject.stageRunId() == null) {
            throw new IllegalArgumentException("a stage queue item requires a stage run");
        }
        if (queuePriority.concurrencyKey() == null
                || queuePriority.concurrencyKey().isBlank()
                || queuePriority.concurrencyKey().length() > 128) {
            throw new IllegalArgumentException("queue concurrency key is required");
        }
        if (queuePriority.priority() < 0 || queuePriority.priority() > 9) {
            throw new IllegalArgumentException("queue priority must be between 0 and 9");
        }
        if (queuePriority.state() == null
                || timing.queuedAt() == null
                || timing.expiresAt() == null
                || timing.createdAt() == null
                || timing.updatedAt() == null) {
            throw new IllegalArgumentException("queue lifecycle timestamps are required");
        }
    }

    public PipelineQueueItem(
            UUID id,
            UUID tenantId,
            SubjectType subjectType,
            UUID subjectId,
            UUID runId,
            UUID stageRunId,
            String concurrencyKey,
            int priority,
            State state,
            Instant queuedAt,
            Instant expiresAt,
            String claimToken,
            Instant claimExpiresAt,
            Instant createdAt,
            Instant updatedAt) {
        this(
                new QueueSubject(id, tenantId, subjectType, subjectId, runId, stageRunId),
                new QueuePriority(concurrencyKey, priority, state),
                new QueueClaim(claimToken, claimExpiresAt),
                new QueueTiming(queuedAt, expiresAt, createdAt, updatedAt));
    }

    public UUID id() {
        return subject.id();
    }

    public UUID tenantId() {
        return subject.tenantId();
    }

    public SubjectType subjectType() {
        return subject.subjectType();
    }

    public UUID subjectId() {
        return subject.subjectId();
    }

    public UUID runId() {
        return subject.runId();
    }

    public UUID stageRunId() {
        return subject.stageRunId();
    }

    public String concurrencyKey() {
        return queuePriority.concurrencyKey();
    }

    public int priority() {
        return queuePriority.priority();
    }

    public State state() {
        return queuePriority.state();
    }

    public String claimToken() {
        return claim.claimToken();
    }

    public Instant claimExpiresAt() {
        return claim.claimExpiresAt();
    }

    public Instant queuedAt() {
        return timing.queuedAt();
    }

    public Instant expiresAt() {
        return timing.expiresAt();
    }

    public Instant createdAt() {
        return timing.createdAt();
    }

    public Instant updatedAt() {
        return timing.updatedAt();
    }
}
