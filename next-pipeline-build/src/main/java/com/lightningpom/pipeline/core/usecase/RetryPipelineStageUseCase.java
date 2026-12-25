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
package com.lightningpom.pipeline.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.pipeline.core.pipeline.PipelineIdempotencyConflictException;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunStore;
import com.lightningpom.pipeline.core.pipeline.PipelineStageNotRetryableException;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRetryAccepted;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRetryRequest;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStore;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Manual retry of one terminal v2 aggregate stage or instance and its graph descendants. */
public final class RetryPipelineStageUseCase {

    public static final String RETRY_STAGE = "pipeline.run.retry.stage";

    private final PipelineRunStore runs;
    private final PipelineStageStore stages;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final Duration lease;

    public RetryPipelineStageUseCase(
            PipelineRunStore runs,
            PipelineStageStore stages,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            Duration lease) {
        this.runs = runs;
        this.stages = stages;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.lease = lease == null || lease.isNegative() || lease.isZero() ? Duration.ofSeconds(90) : lease;
    }

    public PipelineStageRetryAccepted retry(
            Principal caller,
            TenantId tenant,
            UUID runId,
            UUID stageRunId,
            String instanceKey,
            String targetKey,
            String idempotencyKey,
            Instant now) {
        RoleBasedAuthorizer.require(caller, Action.RUN_PIPELINES, tenant);
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 128) {
            throw new PipelineStageNotRetryableException("idempotencyKey is required and at most 128 characters");
        }
        PipelineRun run = runs.findRun(tenant.value(), runId)
                .orElseThrow(() -> new PipelineNotFoundException("pipeline run not found"));
        if (run.execution().definitionFormatVersion() != 2) {
            throw new PipelineStageNotRetryableException("v1 runs use the rerun operation");
        }
        PipelineStageRun stage = stages.findStage(tenant.value(), stageRunId)
                .filter(found -> found.runId().equals(runId))
                .orElseThrow(() -> new PipelineNotFoundException("pipeline stage not found"));
        if (stage.rowRole() != PipelineStageRowRole.AGGREGATE) {
            throw new PipelineStageNotRetryableException("only aggregate stages can be retried");
        }
        String selectedInstance = instanceKey == null ? "" : instanceKey;
        String selectedTarget = targetKey == null ? "" : targetKey;
        if (!selectedInstance.isEmpty()
                && !selectedInstance.equals(stage.execution().instanceKey())) {
            throw new PipelineStageNotRetryableException("instanceKey does not match the stage");
        }
        if (!selectedTarget.isEmpty() && !selectedTarget.equals(stage.targetKey())) {
            throw new PipelineStageNotRetryableException("targetKey does not match the stage");
        }
        String requestHash = requestHash(stageRunId, selectedInstance, selectedTarget);
        Optional<PipelineStageRetryRequest> prior = stages.findStageRetryRequest(tenant.value(), runId, idempotencyKey);
        if (prior.isPresent()) {
            return replay(prior.get(), requestHash);
        }
        if (!stage.isTerminal()) {
            throw new PipelineStageNotRetryableException("only terminal aggregate stages can be retried");
        }
        if (run.status() != PipelineRunStatus.RUNNING && !run.status().isTerminal()) {
            throw new PipelineStageNotRetryableException("paused or cancelling runs cannot retry a stage");
        }
        List<PipelineStageRun> rows = stages.stages(tenant.value(), runId);
        List<PipelineStageSnapshot> definitions = stages.runStageSnapshots(tenant.value(), runId);
        Set<String> descendants = descendants(definitions, stage.stageKey());
        boolean activeDescendant = rows.stream()
                .filter(row -> descendants.contains(row.stageKey()))
                .anyMatch(row -> row.rowRole() == PipelineStageRowRole.AGGREGATE && !row.isTerminal());
        if (activeDescendant) {
            throw new PipelineStageNotRetryableException("a transitive descendant is still active");
        }
        if (stage.execution().parentStageRunId() == null) {
            boolean activeInstance = rows.stream()
                    .filter(row -> row.rowRole() == PipelineStageRowRole.AGGREGATE
                            && stage.id().equals(row.execution().parentStageRunId()))
                    .anyMatch(row -> !row.isTerminal());
            if (activeInstance) {
                throw new PipelineStageNotRetryableException("the stage still has active instances");
            }
        }
        int attempt = stage.currentAttempt() + 1;
        PipelineStageRetryRequest request = new PipelineStageRetryRequest(
                UUID.randomUUID(),
                tenant.value(),
                runId,
                stageRunId,
                selectedInstance,
                selectedTarget,
                idempotencyKey,
                requestHash,
                attempt,
                now);
        unitOfWork.run(() -> {
            if (!stages.createStageRetryRequest(request)) {
                PipelineStageRetryRequest existing = stages.findStageRetryRequest(tenant.value(), runId, idempotencyKey)
                        .orElseThrow(() -> new PipelineStageNotRetryableException("stage retry request conflicts"));
                if (!existing.requestSha256().equals(requestHash)) {
                    throw new PipelineIdempotencyConflictException("idempotencyKey was used for another stage retry");
                }
                return null;
            }
            PipelineRun current = run;
            if (run.status().isTerminal()) {
                if (!runs.reopenRunForStageRetry(
                        tenant.value(), runId, run.status(), caller.id(), now.plus(lease), now)) {
                    throw new PipelineStageNotRetryableException("pipeline run left its terminal state");
                }
                current = runs.findRun(tenant.value(), runId)
                        .orElseThrow(() -> new PipelineNotFoundException("pipeline run not found"));
            }
            long token = current.fencingToken();
            if (!stages.resetStageForRetry(
                    tenant.value(), runId, stageRunId, token, PipelineStageStatus.QUEUED, now, "{}", now)) {
                throw new PipelineStageNotRetryableException("pipeline stage left its terminal state");
            }
            if (stage.execution().parentStageRunId() == null) {
                for (PipelineStageRun row : rows) {
                    if (row.rowRole() == PipelineStageRowRole.AGGREGATE
                            && stage.id().equals(row.execution().parentStageRunId())
                            && !stages.resetStageForRetry(
                                    tenant.value(),
                                    runId,
                                    row.id(),
                                    token,
                                    PipelineStageStatus.QUEUED,
                                    now,
                                    "{}",
                                    now)) {
                        throw new PipelineStageNotRetryableException("pipeline instance left its terminal state");
                    }
                }
            } else {
                PipelineStageRun parent = rows.stream()
                        .filter(row -> row.id().equals(stage.execution().parentStageRunId()))
                        .findFirst()
                        .orElseThrow(() -> new PipelineNotFoundException("parent stage not found"));
                if (!stages.resetStageForRetry(
                        tenant.value(), runId, parent.id(), token, PipelineStageStatus.RUNNING, null, "{}", now)) {
                    throw new PipelineStageNotRetryableException("parent stage left its terminal state");
                }
            }
            for (String key : descendants) {
                for (PipelineStageRun row : rows) {
                    if (row.rowRole() != PipelineStageRowRole.AGGREGATE
                            || !row.stageKey().equals(key)) {
                        continue;
                    }
                    if (!stages.resetStageForRetry(
                            tenant.value(), runId, row.id(), token, PipelineStageStatus.PENDING, null, "{}", now)) {
                        throw new PipelineStageNotRetryableException("descendant stage left its terminal state");
                    }
                }
            }
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    RETRY_STAGE,
                    AuditTargets.PIPELINE_RUN + runId,
                    AuditDetails.of(
                            "runId", runId.toString(),
                            "stageRunId", stageRunId.toString(),
                            "stageKey", stage.stageKey(),
                            "attempt", attempt,
                            "runNo", run.runNo(),
                            "status", "ACCEPTED"),
                    now));
            return null;
        });
        return new PipelineStageRetryAccepted(runId, stageRunId, attempt);
    }

    private static PipelineStageRetryAccepted replay(PipelineStageRetryRequest request, String requestHash) {
        if (!request.requestSha256().equals(requestHash)) {
            throw new PipelineIdempotencyConflictException("idempotencyKey was used for another stage retry");
        }
        return new PipelineStageRetryAccepted(
                request.runId(), request.stageRunId(), request.resultAttempt() == null ? 1 : request.resultAttempt());
    }

    private static Set<String> descendants(List<PipelineStageSnapshot> definitions, String stageKey) {
        Map<String, List<String>> dependents = new HashMap<>();
        for (PipelineStageSnapshot definition : definitions) {
            for (var dependency : definition.dependsOn()) {
                dependents
                        .computeIfAbsent(dependency.stageKey(), _ -> new ArrayList<>())
                        .add(definition.stageKey());
            }
        }
        Set<String> result = new HashSet<>();
        ArrayDeque<String> pending = new ArrayDeque<>();
        pending.add(stageKey);
        while (!pending.isEmpty()) {
            for (String key : dependents.getOrDefault(pending.remove(), List.of())) {
                if (result.add(key)) {
                    pending.add(key);
                }
            }
        }
        return result;
    }

    private static String requestHash(UUID stageRunId, String instanceKey, String targetKey) {
        String value = stageRunId + "\n" + instanceKey + "\n" + targetKey;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }
}
