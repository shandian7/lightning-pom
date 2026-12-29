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

import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PlatformAdminStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.pipeline.core.pipeline.PipelineAdmissionStore;
import com.lightningpom.pipeline.core.pipeline.PipelineConcurrencyPolicy;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueItem;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class ManagePipelineQuotaUseCase {

    public static final Action ACTION = Action.MANAGE_PIPELINE_QUOTA;
    public static final String ADMIT = "pipeline.queue.admit";
    public static final String EXPIRE = "pipeline.queue.expire";
    public static final String CANCEL = "pipeline.queue.cancel";
    public static final String UPDATE_POLICY = "pipeline.quota.update";

    private final PipelineAdmissionStore admission;
    private final PlatformAdminStore platformAdmins;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public ManagePipelineQuotaUseCase(
            PipelineAdmissionStore admission,
            PlatformAdminStore platformAdmins,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        this.admission = admission;
        this.platformAdmins = platformAdmins;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public PageResult<PipelineQueueItem> queue(
            Principal caller, UUID tenantId, PipelineQueueItem.State state, PageRequest page) {
        requirePlatformAdmin(caller);
        List<PipelineQueueItem> rows = tenantId == null
                ? admission.allQueueItems(state, page.size(), page.offset())
                : admission.queueItems(tenantId, state, page.size(), page.offset());
        int total = tenantId == null ? admission.countAllQueueItems(state) : admission.countQueueItems(tenantId, state);
        return PageResult.of(rows, total, page);
    }

    public PageResult<PipelineConcurrencyPolicy> policies(Principal caller, PageRequest page) {
        requirePlatformAdmin(caller);
        return PageResult.of(admission.policies(page.size(), page.offset()), admission.countPolicies(), page);
    }

    public PipelineConcurrencyPolicy updatePolicy(Principal caller, PolicyRequest request, Instant now) {
        requirePlatformAdmin(caller);
        validatePolicyRequest(request);
        PolicyTarget target = resolveTarget(request);
        PipelineConcurrencyPolicy current = admission
                .findPolicy(target.tenantId(), request.scope(), target.scopeKey())
                .orElse(null);
        requireExpectedVersion(current, request.expectedVersion());
        PipelineConcurrencyPolicy requested = requestedPolicy(request, target, current, caller.id(), now);
        return unitOfWork.run(() -> savePolicy(caller, requested, current, now));
    }

    private record PolicyTarget(UUID tenantId, String scopeKey) {}

    private static void validatePolicyRequest(PolicyRequest request) {
        validatePolicyIdentity(request);
        validatePolicyNumbers(request);
    }

    private static void validatePolicyIdentity(PolicyRequest request) {
        if (request == null
                || request.scope() == null
                || request.scopeKey() == null
                || request.scopeKey().isBlank()) {
            throw new IllegalArgumentException("policy scope and scopeKey are required");
        }
        if (request.scopeKey().length() > 128) {
            throw new IllegalArgumentException("policy scopeKey is at most 128 characters");
        }
        if (request.scope() == PipelineConcurrencyPolicy.Scope.DEFINITION
                && (request.tenantId() == null || request.tenantId().isBlank())) {
            throw new IllegalArgumentException("definition policies require tenantId");
        }
    }

    private static void validatePolicyNumbers(PolicyRequest request) {
        if (request.maxActiveRuns() < 1
                || request.maxActiveStages() < 1
                || request.weight() < 1
                || request.weight() > 100) {
            throw new IllegalArgumentException("policy limits and weight are outside their supported range");
        }
    }

    private static PolicyTarget resolveTarget(PolicyRequest request) {
        UUID tenantId = switch (request.scope()) {
            case GLOBAL -> PipelineConcurrencyPolicy.GLOBAL_TENANT;
            case TENANT -> UUID.fromString(request.scopeKey());
            case DEFINITION -> UUID.fromString(request.tenantId());
        };
        String scopeKey = request.scope() == PipelineConcurrencyPolicy.Scope.GLOBAL ? "*" : request.scopeKey();
        return new PolicyTarget(tenantId, scopeKey);
    }

    private static void requireExpectedVersion(PipelineConcurrencyPolicy current, long expectedVersion) {
        if (current == null && expectedVersion != 0) {
            throw new PipelineConflictException("concurrency policy version conflict", null);
        }
        if (current != null && current.version() != expectedVersion) {
            throw new PipelineConflictException("concurrency policy version conflict", null);
        }
    }

    private static PipelineConcurrencyPolicy requestedPolicy(
            PolicyRequest request,
            PolicyTarget target,
            PipelineConcurrencyPolicy current,
            String callerId,
            Instant now) {
        return new PipelineConcurrencyPolicy(
                target.tenantId(),
                request.scope(),
                target.scopeKey(),
                request.maxActiveRuns(),
                request.maxActiveStages(),
                request.weight(),
                current == null ? 1 : current.version() + 1,
                callerId,
                now);
    }

    private PipelineConcurrencyPolicy savePolicy(
            Principal caller, PipelineConcurrencyPolicy requested, PipelineConcurrencyPolicy current, Instant now) {
        PipelineConcurrencyPolicy result = current == null
                ? admission.savePolicy(requested)
                : admission.updatePolicy(requested, current.version())
                        ? admission
                                .findPolicy(requested.tenantId(), requested.scope(), requested.scopeKey())
                                .orElseThrow()
                        : null;
        if (result == null) {
            throw new PipelineConflictException("concurrency policy version conflict", null);
        }
        audit.append(AuditEvent.of(
                caller.tenant(),
                caller.id(),
                UPDATE_POLICY,
                AuditTargets.PIPELINE_CONCURRENCY_POLICY + requested.scope() + ":" + requested.scopeKey(),
                AuditDetails.of(
                        "scope", requested.scope().name(),
                        "scopeKey", requested.scopeKey(),
                        "tenantId", requested.tenantId().toString(),
                        "version", result.version(),
                        "maxActiveRuns", result.maxActiveRuns(),
                        "maxActiveStages", result.maxActiveStages(),
                        "weight", result.weight()),
                now));
        return result;
    }

    public PipelineQueueItem admit(Principal caller, UUID queueItemId, String reason, Instant now) {
        requirePlatformAdmin(caller);
        PipelineQueueItem item = requireQueueItem(queueItemId);
        if (item.state() == PipelineQueueItem.State.ADMITTED) {
            return item;
        }
        if (item.state() != PipelineQueueItem.State.WAITING && item.state() != PipelineQueueItem.State.CLAIMED) {
            throw new PipelineConflictException("queue item is not admissible", null);
        }
        requireReason(reason);
        PipelineQueueItem admitted = unitOfWork.run(() -> {
            String token = item.claimToken();
            if (item.state() == PipelineQueueItem.State.WAITING) {
                token = UUID.randomUUID().toString();
                if (!admission.claimQueueItem(item.tenantId(), item.id(), token, now.plusSeconds(30), now)) {
                    throw new PipelineConflictException("queue item claim changed", null);
                }
            }
            if (!admission.admitQueueItem(item.tenantId(), item.id(), token, now)
                    || !admission.admitSubject(item.tenantId(), item.subjectType(), item.subjectId(), now)) {
                throw new PipelineConflictException("queue item admission changed", null);
            }
            audit.append(AuditEvent.of(
                    caller.tenant(),
                    caller.id(),
                    ADMIT,
                    AuditTargets.PIPELINE_QUEUE + item.id(),
                    AuditDetails.of(
                            "tenantId", item.tenantId().toString(),
                            "runId", item.runId().toString(),
                            "subjectType", item.subjectType().name(),
                            "subjectId", item.subjectId().toString(),
                            "reason", reason),
                    now));
            return admission.findQueueItem(item.tenantId(), item.id()).orElseThrow();
        });
        return admitted;
    }

    public PipelineQueueItem expire(Principal caller, UUID queueItemId, String reason, Instant now) {
        requirePlatformAdmin(caller);
        PipelineQueueItem item = requireQueueItem(queueItemId);
        if (item.state() == PipelineQueueItem.State.EXPIRED) {
            return item;
        }
        if (item.state() != PipelineQueueItem.State.WAITING && item.state() != PipelineQueueItem.State.CLAIMED) {
            throw new PipelineConflictException("queue item is not expireable", null);
        }
        requireReason(reason);
        return unitOfWork.run(() -> {
            if (!admission.expireQueueItem(item.tenantId(), item.id(), now)
                    || !admission.expireSubject(item.tenantId(), item.subjectType(), item.subjectId(), now)) {
                throw new PipelineConflictException("queue item expiry changed", null);
            }
            audit.append(AuditEvent.of(
                    caller.tenant(),
                    caller.id(),
                    EXPIRE,
                    AuditTargets.PIPELINE_QUEUE + item.id(),
                    AuditDetails.of(
                            "tenantId", item.tenantId().toString(),
                            "runId", item.runId().toString(),
                            "subjectType", item.subjectType().name(),
                            "subjectId", item.subjectId().toString(),
                            "reason", reason),
                    now));
            return admission.findQueueItem(item.tenantId(), item.id()).orElseThrow();
        });
    }

    private PipelineQueueItem requireQueueItem(UUID queueItemId) {
        return admission
                .findQueueItemGlobally(queueItemId)
                .orElseThrow(() -> new PipelineNotFoundException("pipeline queue item not found"));
    }

    private void requirePlatformAdmin(Principal caller) {
        RoleBasedAuthorizer.requirePlatformAdmin(platformAdmins, caller);
    }

    private static void requireReason(String reason) {
        if (reason == null || reason.isBlank() || reason.length() > 512) {
            throw new IllegalArgumentException("reason is required and at most 512 characters");
        }
    }

    public record PolicyRequest(
            PipelineConcurrencyPolicy.Scope scope,
            String scopeKey,
            String tenantId,
            int maxActiveRuns,
            int maxActiveStages,
            int weight,
            long expectedVersion) {}
}
