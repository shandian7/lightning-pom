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
        if (store.stages(run.tenantId(), run.id()).stream()
                .anyMatch(stage -> stage.stageKey().equals(definition.stageKey())
                        && stage.targetKey().isEmpty())) {
            return;
        }
        Instant now = clock.instant();
        boolean failureLike = PipelineState.failureLike(existing);
        List<PipelineStageRun> blocking = existing;
        if (definition.parallelGroup() != null && !definition.parallelGroup().isBlank()) {
            blocking = existing.stream()
                    .filter(stage -> snapshot.stages().stream()
                            .noneMatch(peer -> peer.stageKey().equals(stage.stageKey())
                                    && definition.parallelGroup().equals(peer.parallelGroup())))
                    .toList();
        }
        boolean stoppedByFailure = PipelineState.stoppedByFailure(snapshot.stages(), blocking);
        if (!PipelineState.eligible(definition, failureLike, stoppedByFailure, false)) {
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
            return;
        }
        Map<String, PipelineStageSnapshot> prior = new LinkedHashMap<>();
        for (PipelineStageSnapshot candidate : snapshot.stages()) {
            if (candidate.positionIndex() < definition.positionIndex()) {
                prior.put(candidate.stageKey(), candidate);
            }
        }
        TenantId tenant = TenantId.parse(run.tenantId().toString());
        try {
            validator.validateRuntimeReferences(tenant, definition, prior);
        } catch (StageRefInvalidException e) {
            failStageCreation(run, definition, "REFERENCE_GONE", e);
            return;
        }
        Resolved resolved;
        try {
            resolved = resolver.resolve(run, definition, existing);
        } catch (PipelineExecutor.UpstreamNotBuiltException | IllegalStateException | StageRefInvalidException e) {
            String code = e instanceof PipelineExecutor.UpstreamNotBuiltException
                    ? "UPSTREAM_NOT_BUILT"
                    : e instanceof StageRefInvalidException ? "STAGE_CONFIG_INVALID" : "REFERENCE_GONE";
            failStageCreation(run, definition, code, e);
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
