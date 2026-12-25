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
package com.lightningpom.pipeline.controlplane.pipeline;

import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.pipeline.core.pipeline.PipelineChainEnqueuer;
import com.lightningpom.pipeline.core.pipeline.PipelineChainEvent;
import com.lightningpom.pipeline.core.pipeline.PipelineChainInvalidException;
import com.lightningpom.pipeline.core.pipeline.PipelineChainStore;
import com.lightningpom.pipeline.core.pipeline.PipelineChainTrigger;
import com.lightningpom.pipeline.core.pipeline.PipelineChainValidator;
import com.lightningpom.pipeline.core.pipeline.PipelineConditionInvalidException;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineExecutionMode;
import com.lightningpom.pipeline.core.pipeline.PipelineOutput;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunQueries;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Writes matching chain events and the run's enqueue marker in the run-terminal transaction. */
@Component
@ConditionalOnProperty(name = "lightningpom.pipeline.enabled", havingValue = "true", matchIfMissing = true)
public class PipelineChainOutbox implements PipelineChainEnqueuer {

    private static final Logger LOG = LoggerFactory.getLogger(PipelineChainOutbox.class);
    private static final int SCAN_LIMIT = 200;
    private final PipelineRunQueries runs;
    private final PipelineChainStore chains;
    private final PipelineFeatures features;
    private final UnitOfWork unitOfWork;
    private final AuditRecorder audit;
    private final PipelineMetrics metrics;
    private final Clock clock;
    private Instant afterEndedAt;
    private UUID afterId;

    public PipelineChainOutbox(
            PipelineRunQueries runs,
            PipelineChainStore chains,
            PipelineFeatures features,
            UnitOfWork unitOfWork,
            AuditRecorder audit,
            PipelineMetrics metrics,
            Clock clock) {
        this.runs = runs;
        this.chains = chains;
        this.features = features;
        this.unitOfWork = unitOfWork;
        this.audit = audit;
        this.metrics = metrics;
        this.clock = clock;
    }

    @Override
    public void enqueue(UUID tenantId, UUID runId, Instant now) {
        PipelineRun run = runs.findRun(tenantId, runId).orElse(null);
        if (run == null || !run.isTerminal() || run.execution().chainEnqueuedAt() != null) {
            return;
        }
        if (run.execution().executionMode() == PipelineExecutionMode.DRY_RUN || !features.chains()) {
            chains.markChainEnqueued(tenantId, runId, now);
            return;
        }
        List<PipelineChainTrigger> matches = chains.enabledForUpstream(tenantId, run.definitionId()).stream()
                .filter(chain -> chain.onStatus().matches(run.status()))
                .toList();
        if (matches.isEmpty()) {
            chains.markChainEnqueued(tenantId, runId, now);
            return;
        }
        PipelineDefinitionSnapshot snapshot = PipelineChainPayloads.snapshot(run);
        Map<String, Object> context = PipelineChainPayloads.context(run, now);
        if (snapshot == null || context == null) {
            for (PipelineChainTrigger chain : matches) {
                skip(run, chain, now);
            }
            chains.markChainEnqueued(tenantId, runId, now);
            return;
        }
        List<PipelineOutput> outputs = snapshot.stages().stream()
                .flatMap(stage -> stage.orchestration().outputs().stream())
                .toList();
        for (PipelineChainTrigger chain : matches) {
            boolean matchesExpression;
            try {
                matchesExpression = PipelineChainValidator.whenMatches(
                        chain, snapshot.options().parameters(), outputs, context);
            } catch (PipelineConditionInvalidException | PipelineChainInvalidException _) {
                skip(run, chain, now);
                continue;
            }
            if (matchesExpression) {
                chains.createEvent(event(run, chain, PipelineChainEvent.State.PENDING, null, now));
            }
        }
        chains.markChainEnqueued(tenantId, runId, now);
    }

    public void enqueueDue(Instant now) {
        List<PipelineRun> page = chains.terminalRunsAwaitingChain(now, afterEndedAt, afterId, SCAN_LIMIT);
        for (PipelineRun run : page) {
            afterEndedAt = run.endedAt();
            afterId = run.id();
            try {
                unitOfWork.run(() -> {
                    enqueue(run.tenantId(), run.id(), now);
                    return null;
                });
            } catch (DataAccessException failure) {
                LOG.warn("pipeline chain outbox failed run={}", run.id(), failure);
            }
        }
        if (page.size() < SCAN_LIMIT) {
            afterEndedAt = null;
            afterId = null;
        }
    }

    private void skip(PipelineRun run, PipelineChainTrigger chain, Instant now) {
        PipelineChainEvent skipped = event(run, chain, PipelineChainEvent.State.SKIPPED, "CHAIN_PAYLOAD_INVALID", now);
        if (!chains.createEvent(skipped)) {
            return;
        }
        audit.append(AuditEvent.of(
                com.lightningpom.core.TenantId.parse(run.tenantId().toString()),
                "system:pipeline-chain",
                PipelineChainReconciler.SKIP,
                AuditTargets.PIPELINE_CHAIN_EVENT + skipped.id(),
                AuditDetails.of(
                        "chainId",
                        chain.id().toString(),
                        "runId",
                        run.id().toString(),
                        "reason",
                        "CHAIN_PAYLOAD_INVALID",
                        "status",
                        "SKIPPED"),
                now));
        metrics.chainEvent(PipelineChainEvent.State.SKIPPED, "CHAIN_PAYLOAD_INVALID");
    }

    private static PipelineChainEvent event(
            PipelineRun run, PipelineChainTrigger chain, PipelineChainEvent.State state, String reason, Instant now) {
        return new PipelineChainEvent(
                run.tenantId(),
                UUID.randomUUID(),
                chain.id(),
                chain.upstreamDefinitionId(),
                chain.downstreamDefinitionId(),
                run.id(),
                run.status(),
                chain.onStatus(),
                state,
                reason,
                null,
                0,
                now,
                null,
                null,
                now,
                now);
    }

    @Scheduled(fixedDelayString = "${lightningpom.pipeline.chain-scan-millis:5000}")
    public void scheduledScan() {
        PermissionContext.legacyEntry("scheduler.pipelineChainOutbox.scheduledScan", this::scheduledScanBody);
    }

    private void scheduledScanBody() {
        try {
            enqueueDue(clock.instant());
        } catch (DataAccessException failure) {
            metrics.schedulerFailed(failure.getClass().getSimpleName());
            LOG.warn("pipeline chain outbox scan failed", failure);
        }
    }
}
