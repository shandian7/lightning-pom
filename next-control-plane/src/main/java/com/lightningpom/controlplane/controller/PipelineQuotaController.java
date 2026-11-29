package com.lightningpom.controlplane.controller;

import com.lightningpom.core.Uuids;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.pipeline.PipelineConcurrencyPolicy;
import com.lightningpom.core.pipeline.PipelineQueueItem;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.ManagePipelineQuotaUseCase;
import java.time.Clock;
import java.time.Instant;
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
    private final Clock clock;

    public PipelineQuotaController(ManagePipelineQuotaUseCase quotas, Clock clock) {
        this.quotas = quotas;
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
        return quotas.queue(
                        caller,
                        tenantId == null ? null : Uuids.repository(tenantId),
                        state,
                        PageRequest.of(current, size))
                .map(item -> view(item, clock.instant()));
    }

    @PostMapping("/queue/{queueItemId}/admit")
    public QueueItemView admit(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String queueItemId,
            @RequestBody QueueAction body) {
        return view(
                quotas.admit(caller, Uuids.repository(queueItemId), body.reason(), clock.instant()), clock.instant());
    }

    @PostMapping("/queue/{queueItemId}/expire")
    public QueueItemView expire(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String queueItemId,
            @RequestBody QueueAction body) {
        return view(
                quotas.expire(caller, Uuids.repository(queueItemId), body.reason(), clock.instant()), clock.instant());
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

    private static QueueItemView view(PipelineQueueItem item, Instant now) {
        return new QueueItemView(
                item.id(),
                item.tenantId(),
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

    public record QueueItemView(
            UUID id,
            UUID tenantId,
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
