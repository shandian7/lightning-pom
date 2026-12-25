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

import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.core.pipeline.RunIdentity;
import com.lightningpom.core.pipeline.RunLease;
import com.lightningpom.core.pipeline.RunState;
import com.lightningpom.core.pipeline.RunTiming;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One persisted execution of a pipeline definition.
 *
 * <p>The former 24 flat components are grouped into identity, state, lease and timing plus the execution row.
 * The old accessor names delegate to the groups, and the compatibility constructors remain for existing
 * callers/fixtures; new code should use the grouped canonical constructor.
 */
@SuppressWarnings("PMD.ExcessiveParameterList")
public record PipelineRun(
        RunIdentity identity, RunState state, RunLease lease, RunTiming timing, PipelineRunExecution execution) {

    public PipelineRun {
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(lease, "lease");
        Objects.requireNonNull(timing, "timing");
        Objects.requireNonNull(identity.id(), "id");
        Objects.requireNonNull(identity.tenantId(), "tenantId");
        Objects.requireNonNull(identity.definitionId(), "definitionId");
        Objects.requireNonNull(identity.definitionSnapshotJson(), "definitionSnapshotJson");
        Objects.requireNonNull(state.status(), "status");
        Objects.requireNonNull(identity.triggerSource(), "triggerSource");
        Objects.requireNonNull(identity.triggeredBy(), "triggeredBy");
        Objects.requireNonNull(timing.createdAt(), "createdAt");
        Objects.requireNonNull(timing.updatedAt(), "updatedAt");
        execution = execution == null ? PipelineRunExecution.v1Defaults() : execution;
        if (identity.runNo() < 1 || lease.fencingToken() < 0) {
            throw new IllegalArgumentException("runNo must be positive and fencingToken non-negative");
        }
        if (state.status().isTerminal() && state.endedAt() == null) {
            throw new IllegalArgumentException("a terminal pipeline run carries endedAt");
        }
        if (!state.status().isTerminal() && state.endedAt() != null) {
            throw new IllegalArgumentException("an active pipeline run has no endedAt");
        }
    }

    public PipelineRun(
            UUID id,
            UUID tenantId,
            UUID definitionId,
            int definitionVersion,
            String definitionSnapshotJson,
            long runNo,
            PipelineRunStatus status,
            PipelineTriggerSource triggerSource,
            String triggeredBy,
            String idempotencyKey,
            UUID rerunOf,
            Instant cancelRequestedAt,
            Instant cancelDeadlineAt,
            Instant startedAt,
            Instant endedAt,
            String errorCode,
            String errorMessage,
            String leaseOwnerInstanceId,
            Instant leaseExpiresAt,
            Instant heartbeatAt,
            long fencingToken,
            Instant createdAt,
            Instant updatedAt) {
        this(
                id,
                tenantId,
                definitionId,
                definitionVersion,
                definitionSnapshotJson,
                runNo,
                status,
                triggerSource,
                triggeredBy,
                idempotencyKey,
                rerunOf,
                cancelRequestedAt,
                cancelDeadlineAt,
                startedAt,
                endedAt,
                errorCode,
                errorMessage,
                leaseOwnerInstanceId,
                leaseExpiresAt,
                heartbeatAt,
                fencingToken,
                createdAt,
                updatedAt,
                PipelineRunExecution.v1Defaults());
    }

    public PipelineRun(
            UUID id,
            UUID tenantId,
            UUID definitionId,
            int definitionVersion,
            String definitionSnapshotJson,
            long runNo,
            PipelineRunStatus status,
            PipelineTriggerSource triggerSource,
            String triggeredBy,
            String idempotencyKey,
            UUID rerunOf,
            Instant cancelRequestedAt,
            Instant cancelDeadlineAt,
            Instant startedAt,
            Instant endedAt,
            String errorCode,
            String errorMessage,
            String leaseOwnerInstanceId,
            Instant leaseExpiresAt,
            Instant heartbeatAt,
            long fencingToken,
            Instant createdAt,
            Instant updatedAt,
            PipelineRunExecution execution) {
        this(
                new RunIdentity(
                        id,
                        tenantId,
                        definitionId,
                        definitionVersion,
                        definitionSnapshotJson,
                        runNo,
                        triggerSource,
                        triggeredBy,
                        idempotencyKey,
                        rerunOf),
                new RunState(status, cancelRequestedAt, cancelDeadlineAt, startedAt, endedAt, errorCode, errorMessage),
                new RunLease(leaseOwnerInstanceId, leaseExpiresAt, heartbeatAt, fencingToken),
                new RunTiming(createdAt, updatedAt),
                execution);
    }

    public PipelineRun withRunNo(long runNo) {
        return new PipelineRun(
                new RunIdentity(
                        identity.id(),
                        identity.tenantId(),
                        identity.definitionId(),
                        identity.definitionVersion(),
                        identity.definitionSnapshotJson(),
                        runNo,
                        identity.triggerSource(),
                        identity.triggeredBy(),
                        identity.idempotencyKey(),
                        identity.rerunOf()),
                state,
                lease,
                timing,
                execution);
    }

    public UUID id() {
        return identity.id();
    }

    public UUID tenantId() {
        return identity.tenantId();
    }

    public UUID definitionId() {
        return identity.definitionId();
    }

    public int definitionVersion() {
        return identity.definitionVersion();
    }

    public String definitionSnapshotJson() {
        return identity.definitionSnapshotJson();
    }

    public long runNo() {
        return identity.runNo();
    }

    public PipelineTriggerSource triggerSource() {
        return identity.triggerSource();
    }

    public String triggeredBy() {
        return identity.triggeredBy();
    }

    public String idempotencyKey() {
        return identity.idempotencyKey();
    }

    public UUID rerunOf() {
        return identity.rerunOf();
    }

    public PipelineRunStatus status() {
        return state.status();
    }

    public Instant cancelRequestedAt() {
        return state.cancelRequestedAt();
    }

    public Instant cancelDeadlineAt() {
        return state.cancelDeadlineAt();
    }

    public Instant startedAt() {
        return state.startedAt();
    }

    public Instant endedAt() {
        return state.endedAt();
    }

    public String errorCode() {
        return state.errorCode();
    }

    public String errorMessage() {
        return state.errorMessage();
    }

    public String leaseOwnerInstanceId() {
        return lease.leaseOwnerInstanceId();
    }

    public Instant leaseExpiresAt() {
        return lease.leaseExpiresAt();
    }

    public Instant heartbeatAt() {
        return lease.heartbeatAt();
    }

    public long fencingToken() {
        return lease.fencingToken();
    }

    public Instant createdAt() {
        return timing.createdAt();
    }

    public Instant updatedAt() {
        return timing.updatedAt();
    }

    public boolean isTerminal() {
        return state.status().isTerminal();
    }

    public Integer activeSlot() {
        if (execution.definitionFormatVersion() == 1) {
            return state.status() == PipelineRunStatus.QUEUED
                            || state.status() == PipelineRunStatus.RUNNING
                            || state.status() == PipelineRunStatus.PAUSED
                    ? 1
                    : null;
        }
        return state.status() == PipelineRunStatus.RUNNING
                        || state.status() == PipelineRunStatus.PAUSED
                        || state.status() == PipelineRunStatus.CANCELLING
                ? 1
                : null;
    }
}
