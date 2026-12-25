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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.build.CronSchedule;
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.pipeline.core.pipeline.PipelineDisabledException;
import com.lightningpom.pipeline.core.pipeline.PipelineTrigger;
import com.lightningpom.pipeline.core.pipeline.PipelineTriggerStore;
import com.lightningpom.pipeline.core.pipeline.StageRefInvalidException;
import com.lightningpom.pipeline.core.usecase.RunPipelineUseCase;
import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;

/** Database-leased cron scanning with stable occurrence idempotency and one-shot misfire handling. */
public final class PipelineCronScheduler {

    public static final String MISSED = "pipeline.trigger.missed";
    private static final System.Logger LOG = System.getLogger(PipelineCronScheduler.class.getName());
    private static final int SCAN_LIMIT = 64;
    private static final Duration CLAIM_LEASE = Duration.ofMinutes(1);

    private final PipelineTriggerStore triggers;
    private final RunPipelineUseCase runs;
    private final TenantStore tenants;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final Clock clock;
    private final Duration misfireGrace;
    private final ControlPlaneMetrics metrics;
    private final String owner = UUID.randomUUID().toString();

    public PipelineCronScheduler(
            PipelineTriggerStore triggers,
            RunPipelineUseCase runs,
            TenantStore tenants,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            Clock clock,
            Duration misfireGrace) {
        this(triggers, runs, tenants, audit, unitOfWork, clock, misfireGrace, ControlPlaneMetrics.unrecorded());
    }

    public PipelineCronScheduler(
            PipelineTriggerStore triggers,
            RunPipelineUseCase runs,
            TenantStore tenants,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            Clock clock,
            Duration misfireGrace,
            ControlPlaneMetrics metrics) {
        this.triggers = triggers;
        this.runs = runs;
        this.tenants = tenants;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.clock = clock;
        this.misfireGrace = misfireGrace == null || misfireGrace.isNegative() ? Duration.ofSeconds(60) : misfireGrace;
        this.metrics = metrics;
    }

    @Scheduled(fixedDelayString = "${lightningpom.pipeline.trigger-scan-millis:30000}")
    public void scan() {
        PermissionContext.legacyEntry("scheduler.pipelineCronScheduler.scan", this::scanBody);
    }

    private void scanBody() {
        tick(clock.instant());
    }

    public void tick(Instant now) {
        triggers.cleanupHookRequests(now.minus(Duration.ofMinutes(10)));
        for (PipelineTrigger trigger : triggers.dueCron(now, SCAN_LIMIT)) {
            String claimToken = UUID.randomUUID().toString();
            if (!triggers.claimCron(
                    trigger.tenantId(), trigger.id(), trigger.nextFireAt(), now, now.plus(CLAIM_LEASE), claimToken)) {
                continue;
            }
            process(trigger, claimToken, now);
        }
    }

    private void process(PipelineTrigger trigger, String claimToken, Instant now) {
        TenantId tenant = TenantId.parse(trigger.tenantId().toString());
        FireOutcome outcome = startOccurrence(trigger, tenant, now);
        if (outcome.retryLater()) {
            return;
        }
        Instant next;
        try {
            next = CronSchedule.parse(trigger.cronExpression()).nextAfter(now, ZoneId.of(trigger.timezone()));
        } catch (IllegalArgumentException | IllegalStateException | DateTimeException invalid) {
            LOG.log(
                    System.Logger.Level.ERROR,
                    "pipeline cron expression became invalid trigger=" + trigger.id(),
                    invalid);
            triggers.delete(
                    trigger.tenantId(),
                    trigger.definitionId(),
                    com.lightningpom.pipeline.core.pipeline.PipelineTriggerKind.CRON);
            return;
        }
        completeCron(trigger, claimToken, next, outcome.reason(), now, tenant);
    }

    /** What one cron firing decided: an optional reason why no run exists, or a transient failure to retry later. */
    private record FireOutcome(String reason, boolean retryLater) {}

    private FireOutcome startOccurrence(PipelineTrigger trigger, TenantId tenant, Instant now) {
        if (tenants.statusOf(tenant) == TenantStatus.SUSPENDED) {
            return new FireOutcome("TENANT_SUSPENDED", false);
        }
        if (now.isAfter(trigger.nextFireAt().plus(misfireGrace))) {
            return new FireOutcome("MISSED", false);
        }
        try {
            runs.startAutomatic(
                    tenant,
                    trigger.definitionId(),
                    PipelineTriggerSource.CRON,
                    "pipeline-cron:" + trigger.id(),
                    "cron:" + trigger.nextFireAt().toEpochMilli(),
                    now);
            return new FireOutcome(null, false);
        } catch (PipelineDisabledException | PipelineNotFoundException _) {
            return new FireOutcome("PIPELINE_DISABLED", false);
        } catch (PipelineConflictException | StageRefInvalidException refused) {
            // The run was refused by the pipeline itself. The occurrence is consumed, but it must not
            // be reported as a start: the audit row says why no run exists.
            String reason = refused instanceof PipelineConflictException ? "PIPELINE_CONFLICT" : "STAGE_REF_INVALID";
            LOG.log(
                    System.Logger.Level.WARNING,
                    "pipeline cron occurrence refused trigger=" + trigger.id() + " definition=" + trigger.definitionId()
                            + " reason=" + reason,
                    refused);
            return new FireOutcome(reason, false);
        } catch (DataAccessException transientFailure) {
            // A store failure is not a decision about this occurrence. Leave the claim to expire and
            // advance nothing: writing the next fire time here would mark an occurrence that never ran.
            metrics.schedulerFailed(transientFailure.getClass().getSimpleName());
            LOG.log(
                    System.Logger.Level.WARNING,
                    "pipeline cron trigger could not be recorded trigger=" + trigger.id() + " definition="
                            + trigger.definitionId(),
                    transientFailure);
            return new FireOutcome(null, true);
        }
    }

    /** Advances the trigger and, when this occurrence was missed or refused, appends the audit row with its reason. */
    private void completeCron(
            PipelineTrigger trigger, String claimToken, Instant next, String missReason, Instant now, TenantId tenant) {
        Instant missedAt = missReason == null ? null : now;
        unitOfWork.run(() -> {
            if (!triggers.completeCron(
                    trigger.tenantId(),
                    trigger.id(),
                    trigger.nextFireAt(),
                    claimToken,
                    next,
                    missReason == null ? now : trigger.lastFiredAt(),
                    missedAt,
                    now)) {
                return null;
            }
            if (missReason != null) {
                audit.append(AuditEvent.of(
                        tenant,
                        "system:pipeline-cron",
                        MISSED,
                        AuditTargets.PIPELINE + trigger.definitionId(),
                        AuditDetails.of(
                                "definitionId",
                                trigger.definitionId().toString(),
                                "triggerId",
                                trigger.id().toString(),
                                "kind",
                                "CRON",
                                "reason",
                                missReason),
                        now));
            }
            return null;
        });
    }
}
