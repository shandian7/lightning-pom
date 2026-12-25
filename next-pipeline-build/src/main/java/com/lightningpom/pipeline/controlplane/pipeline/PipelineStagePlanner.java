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
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.pipeline.PipelineConcurrency;
import com.lightningpom.pipeline.core.pipeline.PipelineAdmissionStore;
import com.lightningpom.pipeline.core.pipeline.PipelineConcurrencyPolicy;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueAudit;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueItem;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.ObjectMapper;

/**
 * The queue and admission decisions of a pipeline run: whether it may start now, where it waits, and which
 * waiter goes first.
 *
 * <p>The executor still owns the state machine, but the question "is there capacity and who is next" is a
 * policy question with its own inputs - the admission store, the tenant and global policies, and the aging
 * clock. Keeping it here makes the answer readable without the transition table around it.
 */
final class PipelineStagePlanner {

    private static final Logger LOG = LoggerFactory.getLogger(PipelineStagePlanner.class);

    private final PipelineRunQueries store;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final AuditRecorder audit;
    private PipelineAdmissionStore admission;
    private Duration queueAging = Duration.ofSeconds(300);

    PipelineStagePlanner(PipelineRunQueries store, ObjectMapper mapper, Clock clock, AuditRecorder audit) {
        this.store = store;
        this.mapper = mapper;
        this.clock = clock;
        this.audit = audit;
    }

    /** The admission store and aging window are optional wiring; both can arrive after construction. */
    void configure(PipelineAdmissionStore admission, Duration queueAging) {
        this.admission = admission;
        if (queueAging != null && queueAging.compareTo(Duration.ofSeconds(1)) >= 0) {
            this.queueAging = queueAging;
        }
    }

    int compareQueuedRuns(PipelineRun left, PipelineRun right) {
        int byPriority =
                Integer.compare(effectivePriority(left, clock.instant()), effectivePriority(right, clock.instant()));
        if (byPriority != 0) {
            return byPriority;
        }
        int byWeight = Integer.compare(tenantWeight(left.tenantId()), tenantWeight(right.tenantId()));
        if (byWeight != 0) {
            return byWeight;
        }
        int byTime = Long.compare(
                left.execution().queuedAt() == null
                        ? left.createdAt().toEpochMilli()
                        : left.execution().queuedAt().toEpochMilli(),
                right.execution().queuedAt() == null
                        ? right.createdAt().toEpochMilli()
                        : right.execution().queuedAt().toEpochMilli());
        return byTime != 0 ? byTime : left.id().compareTo(right.id());
    }

    private int effectivePriority(PipelineRun run, Instant now) {
        Instant queuedAt = run.execution().queuedAt() == null
                ? run.createdAt()
                : run.execution().queuedAt();
        // A sub-second window would divide by zero and age a run to a huge priority in one tick.
        long agingSeconds = Math.max(1, queueAging.getSeconds());
        long agingSteps = Math.max(0, Duration.between(queuedAt, now).getSeconds() / agingSeconds);
        return run.execution().priority() - (int) Math.min(9, agingSteps);
    }

    private int tenantWeight(UUID tenantId) {
        return admission
                .findPolicy(tenantId, PipelineConcurrencyPolicy.Scope.TENANT, tenantId.toString())
                .map(PipelineConcurrencyPolicy::weight)
                .orElse(1);
    }

    Admission runAdmission(PipelineRun run) {
        if (admission == null) {
            return Admission.ADMIT;
        }
        PipelineQueueItem item = admission
                .findQueueItemForSubject(run.tenantId(), PipelineQueueItem.SubjectType.RUN, run.id())
                .orElse(null);
        if (item != null && item.state() == PipelineQueueItem.State.ADMITTED) {
            return Admission.ADMIT;
        }
        Policies policies = policiesFor(run);
        PipelineConcurrencyPolicy tenant = policies.tenant();
        PipelineConcurrencyPolicy global = policies.global();
        PipelineConcurrencyPolicy definition = policies.definition();
        PipelineConcurrency concurrency = runConcurrency(run);
        boolean keyLimited = concurrency != null
                && store.countActiveRunsByKey(run.tenantId(), run.execution().concurrencyKey())
                        >= concurrency.maxActiveRuns();
        boolean definitionLimited = definition != null
                && store.countActiveRunsByDefinition(run.tenantId(), run.definitionId()) >= definition.maxActiveRuns();
        if (keyLimited
                || definitionLimited
                || store.countActiveRuns(run.tenantId()) >= tenant.maxActiveRuns()
                || store.countAllActiveRuns() >= global.maxActiveRuns()) {
            PipelineConcurrency.OnLimit onLimit =
                    concurrency == null ? PipelineConcurrency.OnLimit.QUEUE : concurrency.onLimit();
            return switch (onLimit) {
                case QUEUE -> Admission.WAIT;
                case SKIP -> Admission.SKIP;
                case FAIL -> Admission.FAIL;
            };
        }
        return Admission.ADMIT;
    }

    PipelineConcurrency runConcurrency(PipelineRun run) {
        try {
            PipelineDefinitionSnapshot snapshot =
                    mapper.readValue(run.definitionSnapshotJson(), PipelineDefinitionSnapshot.class);
            return snapshot.options().concurrency();
        } catch (RuntimeException invalid) {
            LOG.warn(
                    "pipeline run {} carries an unreadable concurrency snapshot; using conservative defaults",
                    run.id(),
                    invalid);
            return null;
        }
    }

    int queueTtlSeconds(PipelineRun run) {
        PipelineConcurrency concurrency = runConcurrency(run);
        return concurrency == null ? 3600 : concurrency.queueTtlSeconds();
    }

    int stageHolderLimit(PipelineRun run) {
        PipelineConcurrency concurrency = runConcurrency(run);
        return concurrency == null ? 1 : concurrency.maxActiveStages();
    }

    void auditQueue(PipelineRun run, PipelineQueueItem item, String action, String reason, Instant now) {
        PipelineQueueAudit.record(audit, new TenantId(run.tenantId()), item, action, reason, now);
    }

    boolean stageCapacityAvailable(PipelineRun run) {
        if (admission == null) {
            return true;
        }
        Policies policies = policiesFor(run);
        return store.countActiveStages(run.tenantId()) < policies.tenant().maxActiveStages()
                && store.countAllActiveStages() < policies.global().maxActiveStages()
                && (policies.definition() == null
                        || store.countActiveStagesByDefinition(run.tenantId(), run.definitionId())
                                < policies.definition().maxActiveStages());
    }

    private Policies policiesFor(PipelineRun run) {
        PipelineConcurrencyPolicy tenant = admission
                .findPolicyForUpdate(
                        run.tenantId(),
                        PipelineConcurrencyPolicy.Scope.TENANT,
                        run.tenantId().toString())
                .orElseGet(() -> PipelineConcurrencyPolicy.defaults(
                        run.tenantId(),
                        PipelineConcurrencyPolicy.Scope.TENANT,
                        run.tenantId().toString()));
        PipelineConcurrencyPolicy global = admission
                .findPolicyForUpdate(
                        PipelineConcurrencyPolicy.GLOBAL_TENANT, PipelineConcurrencyPolicy.Scope.GLOBAL, "*")
                .orElseGet(() -> PipelineConcurrencyPolicy.defaults(
                        PipelineConcurrencyPolicy.GLOBAL_TENANT, PipelineConcurrencyPolicy.Scope.GLOBAL, "*"));
        PipelineConcurrencyPolicy definition = admission
                .findPolicyForUpdate(
                        run.tenantId(),
                        PipelineConcurrencyPolicy.Scope.DEFINITION,
                        run.definitionId().toString())
                .orElse(null);
        return new Policies(tenant, global, definition);
    }

    PipelineQueueItem stageQueueItem(PipelineStageRun stage) {
        return admission == null
                ? null
                : admission
                        .findQueueItemForSubject(stage.tenantId(), PipelineQueueItem.SubjectType.STAGE, stage.id())
                        .orElse(null);
    }

    boolean stageManuallyAdmitted(PipelineStageRun stage) {
        PipelineQueueItem item = stageQueueItem(stage);
        return item != null && item.state() == PipelineQueueItem.State.ADMITTED;
    }

    void ensureStageQueueItem(PipelineRun run, PipelineStageRun stage, Instant now) {
        if (admission == null || stageQueueItem(stage) != null) {
            return;
        }
        String key = stage.execution().concurrencyKey() == null
                        || stage.execution().concurrencyKey().isBlank()
                ? "stage:" + stage.stageKey()
                : stage.execution().concurrencyKey();
        Instant expiresAt = stage.execution().queueExpiresAt() == null
                ? now.plusSeconds(queueTtlSeconds(run))
                : stage.execution().queueExpiresAt();
        admission.createQueueItem(new PipelineQueueItem(
                UUID.randomUUID(),
                run.tenantId(),
                PipelineQueueItem.SubjectType.STAGE,
                stage.id(),
                run.id(),
                stage.id(),
                key,
                stage.execution().priority(),
                PipelineQueueItem.State.WAITING,
                now,
                expiresAt,
                null,
                null,
                now,
                now));
    }

    boolean admitStageQueueItem(PipelineStageRun stage, Instant now) {
        if (admission == null) {
            return true;
        }
        PipelineQueueItem item = stageQueueItem(stage);
        if (item == null || item.state() == PipelineQueueItem.State.ADMITTED) {
            return true;
        }
        String token = UUID.randomUUID().toString();
        return admission.claimQueueItem(stage.tenantId(), item.id(), token, now.plusSeconds(30), now)
                && admission.admitQueueItem(stage.tenantId(), item.id(), token, now);
    }

    enum Admission {
        ADMIT,
        WAIT,
        SKIP,
        FAIL
    }

    record AdmissionClaim(Admission decision, boolean claimed) {}

    private record Policies(
            PipelineConcurrencyPolicy tenant, PipelineConcurrencyPolicy global, PipelineConcurrencyPolicy definition) {}
}
