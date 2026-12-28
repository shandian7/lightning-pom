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
package com.lightningpom.pipeline.controlplane.application;

import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.concurrency.BoundedContextExecutor;
import com.lightningpom.core.port.ReleaseBackupStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.Principal;
import com.lightningpom.pipeline.client.PullFileUseCase;
import com.lightningpom.pipeline.client.RunScriptUseCase;
import com.lightningpom.pipeline.client.TransferSpool;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.build.BuildRelease;
import com.lightningpom.pipeline.core.build.BuildReleaseDriver;
import com.lightningpom.pipeline.core.build.BuildReleaseFileStore;
import com.lightningpom.pipeline.core.build.BuildReleaseStepStore;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import com.lightningpom.pipeline.core.port.ReleaseFilePusher;
import com.lightningpom.pipeline.core.usecase.FinishBuildReleaseUseCase;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import org.springframework.context.ApplicationEventPublisher;

/**
 * Ships one succeeded run's artifacts from the runner to every target of a release batch.
 *
 * <p>The shape is artifact-major on purpose: the manifest is read once, each artifact is pulled into the
 * control plane's spool once, and that copy is pushed to every target that is still healthy. Pulling the same
 * artifact once per target would multiply the expensive hop by the number of machines; the spool therefore holds
 * one artifact at a time, not the whole release.
 *
 * <p>Per target the order is still the contract: the optional pre script runs before that target's first push
 * (it is the natural place to create the directory, which the agent never does), every artifact is pushed, and
 * the optional post script runs after the last one. A target that fails is finished at the step it failed with
 * the counts delivered so far; the other targets keep going. The batch ends {@code SUCCEEDED}, {@code PARTIAL}
 * or {@code FAILED} from the target terminals.
 *
 * <p>Both hops go through the normal file use cases, so each direction has its own ledger row and its own
 * audit pair. The pull is the one that needs the runner-specific entry: a runner row is not dispatchable,
 * and {@link PullFileUseCase#pullFromRunner} is the door that reads its read-only artifact root without
 * opening the rest of the machine surface.
 *
 * <p>The spool file of every hop is removed in a {@code finally}: the control plane is a bridge between
 * two customer machines, not a third copy that outlives the request.
 *
 * <p>An operator may cancel while the fan-out runs. The driver reads the batch's cancel flag only at step
 * boundaries - before pre scripts, between artifacts, before post scripts - so a push that is already in
 * flight finishes its current file and is then stopped. A target cancelled before its first push carries
 * zero delivered bytes; one cancelled after some pushes keeps the counts of what already landed. The driver
 * never aborts a transfer: the file channel's own cancel is a different promise, and a half-written artifact
 * here would leave the target in a state the release cannot describe.
 *
 * <p>Work runs on a virtual thread so the HTTP request that asked for it can answer 202 immediately.
 * {@link #ship} is the synchronous body and is what the tests drive; a deployment that dies mid-release
 * leaves the batch {@code RUNNING}, which is the truth - nobody wrote a terminal because nobody was left.
 */
@org.springframework.stereotype.Component
public final class BuildReleaseRunner implements BuildReleaseDriver, AutoCloseable {

    /**
     * The chain's record of one captured file. A named constant rather than a literal because the audit
     * vocabulary scan reads constants: a verb written as a bare string would be invisible to the gate that
     * keeps the vocabulary honest.
     */
    public static final String CAPTURE_ACTION = "file.capture";

    private static final System.Logger LOG = System.getLogger(BuildReleaseRunner.class.getName());

    /** The variables a release makes available to its pre/post scripts. */
    static final String VAR_RELEASE_ID = "releaseId";

    static final String VAR_RUN_ID = "runId";

    static final String VAR_CONFIG_ID = "configId";

    static final String VAR_BUILD_NO = "buildNo";

    static final String VAR_TARGET_PATH = "targetPath";

    private final BuildReleaseStepStore steps;
    private final FinishBuildReleaseUseCase finish;
    private final Clock clock;
    private final UnitOfWork unitOfWork;
    private final AuditRecorder audit;
    /**
     * The batch driver, carrying the request MDC into the worker through the shared executor. Batches are
     * dispatched one per driver; a cap of eight keeps many tenants' releases from overlapping without limit.
     */
    private static final int MAX_CONCURRENT_BATCHES = 8;

    private final com.lightningpom.core.concurrency.BoundedContextExecutor executor =
            new com.lightningpom.core.concurrency.BoundedContextExecutor(
                    Executors.newThreadPerTaskExecutor(
                            Thread.ofVirtual().name("build-release-", 0).factory()),
                    MAX_CONCURRENT_BATCHES);
    private final BuildReleaseShipper shipper;

    public BuildReleaseRunner(
            BuildConfigStore configs,
            BuildRunStore runs,
            BuildReleaseStore releases,
            BuildReleaseStepStore steps,
            BuildReleaseFileStore files,
            ReleaseBackupStore backups,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            PullFileUseCase pullFile,
            ReleaseFilePusher pushFile,
            RunScriptUseCase runScript,
            FinishBuildReleaseUseCase finish,
            TransferSpool spool,
            Clock clock,
            ApplicationEventPublisher events) {
        this.steps = steps;
        this.finish = finish;
        this.clock = clock;
        this.unitOfWork = unitOfWork;
        this.audit = audit;
        BuildReleaseTargetIO io = new BuildReleaseTargetIO(files, backups, pullFile, pushFile, runScript, spool, clock);
        BuildReleasePreflight preflight =
                new BuildReleasePreflight(configs, releases, files, backups, pullFile, spool, clock);
        this.shipper = new BuildReleaseShipper(
                configs,
                runs,
                releases,
                finish,
                events,
                clock,
                io,
                preflight,
                BuildReleaseRunner::parallel,
                steps,
                spool,
                this::recordCapture);
    }

    @Override
    public void dispatch(BuildReleaseBatch batch, List<BuildRelease> targets, Principal caller) {
        try {
            executor.execute(PermissionContext.capture(() -> ship(batch, targets, caller)));
        } catch (RejectedExecutionException _) {
            // The rows are already written and the caller is about to hear 202; leaving them RUNNING would
            // claim a driver that does not exist. The terminal says the platform refused to start.
            StepLog log = new StepLog(steps, batch, clock);
            List<TargetRun> work = targets.stream()
                    .map(row -> new TargetRun(finish, row, log, clock))
                    .toList();
            shipper.failAll(
                    batch,
                    work,
                    BuildRelease.INTERNAL,
                    "the release could not be scheduled; this instance is shutting down");
        }
    }

    /**
     * Ends the dispatch executor when the application context closes. A release in flight is interrupted
     * rather than waited for: its batch stays {@code RUNNING}, which is the truth this class already writes
     * down for a driver that died, and a graceful wait would hold the process open for as long as the slowest
     * target takes. Spring calls this because the bean is {@link AutoCloseable}, which is what makes the
     * executor one of the registry's witnessed releases instead of a gap.
     */
    @Override
    public void close() {
        // shutdownNow (not close) keeps the interrupt-now contract above; the shared executor offers both endings.
        executor.shutdownNow();
    }

    /**
     * The whole second hop, synchronously. Package-private so a test drives the orchestration without
     * racing a thread whose only observable is a row.
     */
    void ship(BuildReleaseBatch batch, List<BuildRelease> targets, Principal caller) {
        shipper.ship(batch, targets, caller);
    }

    /**
     * The chain's record of one capture.
     *
     * <p>The transfer itself already wrote its own pair of events; this one says why the bytes were taken
     * off the machine - they were kept so that this release could be taken back later. Without it the chain
     * would show a pull whose reason nobody could read.
     */
    private void recordCapture(BuildRelease target, String relative, long sizeBytes, Principal caller, Instant now) {
        try {
            unitOfWork.run(() -> {
                audit.append(AuditEvent.of(
                        target.tenant(),
                        caller.id(),
                        CAPTURE_ACTION,
                        AuditTargets.AGENT + target.targetAgentId(),
                        AuditDetails.of("path", relative, "bytes", Long.toString(sizeBytes)),
                        now));
                return null;
            });
        } catch (RuntimeException notRecorded) {
            // The capture itself already happened; the chain missing one line is a smaller loss than a
            // release that fails because its own bookkeeping did.
            LOG.log(
                    System.Logger.Level.WARNING,
                    "the capture of " + relative + " did not reach the chain",
                    notRecorded);
        }
    }

    /** Runs one action per target on its own virtual thread and waits for all of them. */
    private static void parallel(List<TargetRun> targets, Consumer<TargetRun> action) {
        if (targets.isEmpty()) {
            return;
        }
        // One permit per target keeps today's one-thread-per-target parallelism; the shared wrapper is what
        // carries this driver's MDC and permission state into each target's worker.
        try (BoundedContextExecutor workers =
                new BoundedContextExecutor(Executors.newVirtualThreadPerTaskExecutor(), Math.max(1, targets.size()))) {
            List<Future<?>> futures = new ArrayList<>(targets.size());
            for (TargetRun target : targets) {
                futures.add(workers.submit(() -> action.accept(target)));
            }
            for (Future<?> future : futures) {
                try {
                    future.get();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("the release was interrupted", interrupted);
                } catch (ExecutionException failed) {
                    throw new IllegalStateException("a release worker failed", failed.getCause());
                }
            }
        }
    }
}
