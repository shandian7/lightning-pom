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
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineState;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.pipeline.core.pipeline.PipelineValidator;
import com.lightningpom.pipeline.core.pipeline.StageRefInvalidException;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Starting one stage row: eligibility, first-attempt resolution, the queued row plus its start under the lease,
 * and the failure rows a bad reference or upstream writes instead.
 *
 * <p>Moved out of {@link PipelineExecutor} so the driver loop reads as "pick, then launch". The launcher holds no
 * state and takes its collaborators through the constructor; two seams are functional because they belong to
 * the executor: resolution ({@link Resolver}) and the continuation that re-drives the run once a skip or a
 * failed creation has been written ({@code resume}).
 */
final class PipelineStageLauncher {

    private final PipelineStore store;
    private final UnitOfWork unitOfWork;
    private final Clock clock;
    private final PipelineValidator validator;
    private final PipelineStageRows rows;
    private final PipelineStageDispatcher dispatcher;
    private final Resolver resolver;
    private final Resume resume;

    PipelineStageLauncher(
            PipelineStore store,
            UnitOfWork unitOfWork,
            Clock clock,
            PipelineValidator validator,
            PipelineStageRows rows,
            PipelineStageDispatcher dispatcher,
            Resolver resolver,
            Resume resume) {
        this.store = store;
        this.unitOfWork = unitOfWork;
        this.clock = clock;
        this.validator = validator;
        this.rows = rows;
        this.dispatcher = dispatcher;
        this.resolver = resolver;
        this.resume = resume;
    }

    /** Re-drives a run after a skip or failed creation has been written; the executor owns when that happens. */
    interface Resume {
        void drive(PipelineRun run);
    }

    /** Resolves one definition against the rows already present; the executor supplies its planner-backed step. */
    interface Resolver {
        Resolved resolve(PipelineRun run, PipelineStageSnapshot definition, List<PipelineStageRun> existing);
    }

    void createAndStart(
            PipelineRun run,
            PipelineDefinitionSnapshot snapshot,
            PipelineStageSnapshot definition,
            List<PipelineStageRun> existing) {
        if (hasStageRow(run, definition)) {
            return;
        }
        Instant now = clock.instant();
        boolean failureLike = PipelineState.failureLike(existing);
        List<PipelineStageRun> blocking = blockingStages(snapshot, definition, existing);
        boolean stoppedByFailure = PipelineState.stoppedByFailure(snapshot.stages(), blocking);
        if (!PipelineState.eligible(definition, failureLike, stoppedByFailure, false)) {
            skipStage(run, definition, failureLike, now);
            return;
        }
        TenantId tenant = TenantId.parse(run.tenantId().toString());
        try {
            validator.validateRuntimeReferences(tenant, definition, priorStages(snapshot, definition));
        } catch (StageRefInvalidException e) {
            failStageCreation(run, definition, "REFERENCE_GONE", e);
            return;
        }
        Resolved resolved;
        try {
            resolved = resolver.resolve(run, definition, existing);
        } catch (PipelineExecutor.UpstreamNotBuiltException | IllegalStateException | StageRefInvalidException e) {
            failStageCreation(run, definition, resolutionCode(e), e);
            return;
        }
        PipelineStageRun created =
                rows.stage(run, definition, resolved.json(), resolved.targetKind(), resolved.targetId());
        unitOfWork.run(() -> {
            store.createStage(created, run.fencingToken());
            if (!store.startStage(
                    run.tenantId(),
                    created.id(),
                    run.fencingToken(),
                    now,
                    now.plusSeconds(definition.timeoutSeconds()))) {
                throw new IllegalStateException("stage could not be started under the current lease");
            }
        });
        dispatcher.execute(run, definition, created, resolved);
    }

    private boolean hasStageRow(PipelineRun run, PipelineStageSnapshot definition) {
        return store.stages(run.tenantId(), run.id()).stream()
                .anyMatch(stage -> stage.stageKey().equals(definition.stageKey())
                        && stage.targetKey().isEmpty());
    }

    private static List<PipelineStageRun> blockingStages(
            PipelineDefinitionSnapshot snapshot, PipelineStageSnapshot definition, List<PipelineStageRun> existing) {
        if (definition.parallelGroup() == null || definition.parallelGroup().isBlank()) {
            return existing;
        }
        return existing.stream()
                .filter(stage -> snapshot.stages().stream()
                        .noneMatch(peer -> peer.stageKey().equals(stage.stageKey())
                                && definition.parallelGroup().equals(peer.parallelGroup())))
                .toList();
    }

    private static Map<String, PipelineStageSnapshot> priorStages(
            PipelineDefinitionSnapshot snapshot, PipelineStageSnapshot definition) {
        Map<String, PipelineStageSnapshot> prior = new LinkedHashMap<>();
        for (PipelineStageSnapshot candidate : snapshot.stages()) {
            if (candidate.positionIndex() < definition.positionIndex()) {
                prior.put(candidate.stageKey(), candidate);
            }
        }
        return prior;
    }

    private void skipStage(PipelineRun run, PipelineStageSnapshot definition, boolean failureLike, Instant now) {
        PipelineStageRun skipped = rows.stage(run, definition, "{}", null, null);
        unitOfWork.run(() -> {
            store.createStage(skipped, run.fencingToken());
            store.finishStage(
                    run.tenantId(),
                    run.id(),
                    skipped.id(),
                    run.fencingToken(),
                    PipelineStageStatus.SKIPPED,
                    null,
                    null,
                    failureLike ? "PREVIOUS_FAILED" : "RUN_IF_NOT_MET",
                    now);
        });
        resume.drive(run);
    }

    private static String resolutionCode(RuntimeException failure) {
        if (failure instanceof PipelineExecutor.UpstreamNotBuiltException) {
            return "UPSTREAM_NOT_BUILT";
        }
        return failure instanceof StageRefInvalidException ? "STAGE_CONFIG_INVALID" : "REFERENCE_GONE";
    }

    private void failStageCreation(
            PipelineRun run, PipelineStageSnapshot definition, String code, RuntimeException failure) {
        Instant now = clock.instant();
        PipelineStageRun failed = rows.stage(run, definition, "{}", null, null);
        unitOfWork.run(() -> {
            store.createStage(failed, run.fencingToken());
            store.finishStage(
                    run.tenantId(),
                    run.id(),
                    failed.id(),
                    run.fencingToken(),
                    PipelineStageStatus.FAILED,
                    code,
                    PipelinePayloads.boundedMessage(failure.getMessage()),
                    null,
                    now);
        });
        resume.drive(run);
    }

    void link(
            PipelineRun run,
            PipelineStageRun stage,
            UUID buildRunId,
            UUID releaseBatchId,
            UUID scriptRunId,
            UUID commandRunId,
            UUID notificationDeliveryId,
            UUID runnerId,
            UUID upstreamStageRunId) {
        unitOfWork.run(() -> store.linkStage(
                run.tenantId(),
                stage.id(),
                run.fencingToken(),
                buildRunId,
                releaseBatchId,
                scriptRunId,
                commandRunId,
                notificationDeliveryId,
                runnerId,
                upstreamStageRunId,
                clock.instant()));
    }
}
