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
package com.lightningpom.pipeline.controlplane.controller;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.Uuids;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Principal;
import com.lightningpom.pipeline.core.pipeline.PipelineConcurrencyPolicy;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueItem;
import com.lightningpom.pipeline.core.usecase.ManagePipelineQuotaUseCase;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/pipeline-admin")
@ConditionalOnProperty(name = "lightningpom.pipeline.enabled", havingValue = "true", matchIfMissing = true)
public class PipelineQuotaController {

    private final ManagePipelineQuotaUseCase quotas;
    private final TenantStore tenants;
    private final Clock clock;

    public PipelineQuotaController(ManagePipelineQuotaUseCase quotas, TenantStore tenants, Clock clock) {
        this.quotas = quotas;
        this.tenants = tenants;
        this.clock = clock;
    }

    @GetMapping("/limits")
    public PageResult<PolicyView> policies(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        return quotas.policies(caller, PageRequest.of(current, size)).map(PipelineQuotaController::view);
    }

    @PutMapping("/limits")
    public PolicyView updatePolicy(
            @AuthenticationPrincipal Principal caller, @RequestBody ManagePipelineQuotaUseCase.PolicyRequest body) {
        return view(quotas.updatePolicy(caller, body, clock.instant()));
    }

    @GetMapping("/queue")
    public PageResult<QueueItemView> queue(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(name = "tenantId", required = false) String tenantId,
            @RequestParam(name = "state", required = false) PipelineQueueItem.State state,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        PageResult<PipelineQueueItem> page = quotas.queue(
                caller, tenantId == null ? null : Uuids.repository(tenantId), state, PageRequest.of(current, size));
        // One name read per distinct tenant on the page: the queue is a platform view across every tenant, so
        // the column has to say which tenant it means rather than printing a uuid nobody can act on.
        Map<UUID, String> tenantNames = new HashMap<>();
        page.records().stream()
                .map(PipelineQueueItem::tenantId)
                .distinct()
                .forEach(id -> tenants.displayNameOf(new TenantId(id)).ifPresent(name -> tenantNames.put(id, name)));
        Instant now = clock.instant();
        return page.map(item -> view(item, tenantNames.get(item.tenantId()), now));
    }

    @PostMapping("/queue/{queueItemId}/admit")
    public QueueItemView admit(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String queueItemId,
            @RequestBody QueueAction body) {
        PipelineQueueItem admitted =
                quotas.admit(caller, Uuids.repository(queueItemId), body.reason(), clock.instant());
        return view(admitted, tenantName(admitted.tenantId()), clock.instant());
    }

    @PostMapping("/queue/{queueItemId}/expire")
    public QueueItemView expire(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String queueItemId,
            @RequestBody QueueAction body) {
        PipelineQueueItem expired =
                quotas.expire(caller, Uuids.repository(queueItemId), body.reason(), clock.instant());
        return view(expired, tenantName(expired.tenantId()), clock.instant());
    }

    private static PolicyView view(PipelineConcurrencyPolicy policy) {
        return new PolicyView(
                policy.tenantId(),
                policy.scope(),
                policy.scopeKey(),
                policy.maxActiveRuns(),
                policy.maxActiveStages(),
                policy.weight(),
                policy.version(),
                policy.updatedBy(),
                policy.updatedAt().toEpochMilli());
    }

    /** The registry's name for one tenant; null when no row answers, and the id stays what the operator reads. */
    private String tenantName(UUID tenantId) {
        return tenants.displayNameOf(new TenantId(tenantId)).orElse(null);
    }

    private static QueueItemView view(PipelineQueueItem item, String tenantName, Instant now) {
        return new QueueItemView(
                item.id(),
                item.tenantId(),
                tenantName,
                item.subjectType(),
                item.subjectId(),
                item.runId(),
                item.stageRunId(),
                item.concurrencyKey(),
                item.priority(),
                item.state(),
                item.queuedAt().toEpochMilli(),
                item.expiresAt().toEpochMilli(),
                Math.max(0, now.toEpochMilli() - item.queuedAt().toEpochMilli()));
    }

    public record QueueAction(String reason) {}

    public record PolicyView(
            UUID tenantId,
            PipelineConcurrencyPolicy.Scope scope,
            String scopeKey,
            int maxActiveRuns,
            int maxActiveStages,
            int weight,
            long version,
            String updatedBy,
            long updatedAtEpochMillis) {}

    /** The registry's name rides beside the tenant id; absent when no row answers, and the id stays what is read. */
    public record QueueItemView(
            UUID id,
            UUID tenantId,
            String tenantName,
            PipelineQueueItem.SubjectType subjectType,
            UUID subjectId,
            UUID runId,
            UUID stageRunId,
            String concurrencyKey,
            int priority,
            PipelineQueueItem.State state,
            long queuedAtEpochMillis,
            long expiresAtEpochMillis,
            long waitMillis) {}
}
