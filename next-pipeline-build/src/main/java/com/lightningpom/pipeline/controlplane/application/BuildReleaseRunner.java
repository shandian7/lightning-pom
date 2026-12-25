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

import com.lightningpom.controlplane.session.PipelineProgressEvent;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.build.BuildArtifact;
import com.lightningpom.core.build.BuildArtifacts;
import com.lightningpom.core.build.BuildConfigNotFoundException;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseBatchStatus;
import com.lightningpom.core.build.BuildReleaseFileRollbackState;
import com.lightningpom.core.build.BuildReleaseStatus;
import com.lightningpom.core.build.BuildReleaseStepKind;
import com.lightningpom.core.build.BuildReleaseStepStatus;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildRunNotFoundException;
import com.lightningpom.core.build.BuildRunStatus;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.concurrency.BoundedContextExecutor;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.FilePullGateway.FilePull;
import com.lightningpom.core.port.FilePullGateway.Pulled;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.core.port.ReleaseBackupStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.script.ScriptRun;
import com.lightningpom.core.script.ScriptRunStatus;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.ScriptRunOutcome;
import com.lightningpom.pipeline.client.PullFileUseCase;
import com.lightningpom.pipeline.client.RunScriptUseCase;
import com.lightningpom.pipeline.client.TransferSpool;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.build.BuildRelease;
import com.lightningpom.pipeline.core.build.BuildReleaseDriver;
import com.lightningpom.pipeline.core.build.BuildReleaseFile;
import com.lightningpom.pipeline.core.build.BuildReleaseFileAction;
import com.lightningpom.pipeline.core.build.BuildReleaseFileStore;
import com.lightningpom.pipeline.core.build.BuildReleaseStepStore;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import com.lightningpom.pipeline.core.port.ReleaseFilePusher;
import com.lightningpom.pipeline.core.usecase.FinishBuildReleaseUseCase;
import com.lightningpom.protocol.CommandResult;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.OpaqueBytes;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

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
@Component
public final class BuildReleaseRunner implements BuildReleaseDriver, AutoCloseable {

    /**
     * The chain's record of one captured file. A named constant rather than a literal because the audit
     * vocabulary scan reads constants: a verb written as a bare string would be invisible to the gate that
     * keeps the vocabulary honest.
     */
    public static final String CAPTURE_ACTION = "file.capture";

    private static final System.Logger LOG = System.getLogger(BuildReleaseRunner.class.getName());

    /** The variables a release makes available to its pre/post scripts. */
    private static final String VAR_RELEASE_ID = "releaseId";

    private static final String VAR_RUN_ID = "runId";
    private static final String VAR_CONFIG_ID = "configId";
    private static final String VAR_BUILD_NO = "buildNo";
    private static final String VAR_TARGET_PATH = "targetPath";

    private final BuildConfigStore configs;
    private final BuildRunStore runs;
    private final BuildReleaseStore releases;
    private final BuildReleaseStepStore steps;
    private final BuildReleaseFileStore files;
    private final ReleaseBackupStore backups;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final PullFileUseCase pullFile;
    private final ReleaseFilePusher pushFile;
    private final RunScriptUseCase runScript;
    private final FinishBuildReleaseUseCase finish;
    private final TransferSpool spool;
    private final ApplicationEventPublisher events;
    /**
     * The batch driver, carrying the request MDC into the worker through the shared executor. Batches are
     * dispatched one per driver; a cap of eight keeps many tenants' releases from overlapping without limit.
     */
    private static final int MAX_CONCURRENT_BATCHES = 8;

    private final BoundedContextExecutor executor = new BoundedContextExecutor(
            Executors.newThreadPerTaskExecutor(
                    Thread.ofVirtual().name("build-release-", 0).factory()),
            MAX_CONCURRENT_BATCHES);
    private final Clock clock;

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
        this.configs = configs;
        this.runs = runs;
        this.releases = releases;
        this.steps = steps;
        this.files = files;
        this.backups = backups;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.pullFile = pullFile;
        this.pushFile = pushFile;
        this.runScript = runScript;
        this.finish = finish;
        this.spool = spool;
        this.clock = clock;
        this.events = events;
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
            failAll(
                    batch,
                    work,
                    log,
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
        TenantId tenant = batch.tenant();
        StepLog log = new StepLog(steps, batch, clock);
        List<TargetRun> work = targets.stream()
                .map(row -> new TargetRun(finish, row, log, clock))
                .toList();
        try {
            BuildConfig config = configs.find(tenant, batch.configId())
                    .orElseThrow(() -> new BuildConfigNotFoundException(
                            "no build configuration " + batch.configId() + " in this tenant"));
            BuildRun run = runs.find(tenant, batch.runId())
                    .orElseThrow(() -> new BuildRunNotFoundException(
                            "no run " + batch.runId() + " of configuration " + batch.configId() + " in this tenant"));
            if (run.status() != BuildRunStatus.SUCCEEDED) {
                // The start route refuses this; a row that raced a rewrite of history lands here.
                throw new ReleaseFailure(
                        BuildRelease.NOT_SUCCEEDED,
                        "run " + run.id() + " is " + run.status() + "; only a succeeded run has artifacts");
            }

            sweepExpiredBackups(tenant, clock.instant());
            List<BuildArtifact> artifacts = readManifest(batch, caller, run, log);
            checkBackupBudget(batch, artifacts, work.size(), log);
            for (TargetRun target : work) {
                // The start time is evidence, not a gate: a row that is already terminal still has its own
                // failure and must not be rewritten by this driver.
                releases.startTarget(tenant, target.row.id(), clock.instant());
            }

            boolean stopped = cancelGate(batch, work, log);
            if (!stopped) {
                runPreScripts(batch, caller, run, work, log);
            }
            stopped = stopped || cancelGate(batch, work, log);
            if (!stopped) {
                pushArtifacts(batch, caller, run, work, artifacts, log);
            }
            stopped = stopped || cancelGate(batch, work, log);
            if (!stopped) {
                runPostScripts(batch, caller, run, work, log);
            }
            cancelGate(batch, work, log);

            for (TargetRun target : work) {
                if (!target.finished) {
                    target.succeed();
                }
            }
            finishBatch(batch, work);
        } catch (ReleaseFailure failed) {
            failAll(batch, work, log, failed.code, failed.getMessage());
        } catch (RuntimeException unexpected) {
            LOG.log(
                    System.Logger.Level.ERROR,
                    "build release " + batch.id() + " of run " + batch.runId() + " failed unexpectedly",
                    unexpected);
            failAll(batch, work, log, BuildRelease.INTERNAL, bounded(unexpected));
        }
    }

    /** Runs every target's pre script; a failure finishes that target and leaves the others alone. */
    private void runPreScripts(
            BuildReleaseBatch batch, Principal caller, BuildRun run, List<TargetRun> targets, StepLog log) {
        List<TargetRun> pending =
                targets.stream().filter(target -> !target.finished).toList();
        parallel(pending, target -> {
            Map<String, String> variables = variables(batch, run, target.row);
            if (target.row.preScriptId() == null) {
                log.target(
                        target.row,
                        BuildReleaseStepKind.PRE_SCRIPT,
                        BuildReleaseStepStatus.SKIPPED,
                        "no pre script configured");
                return;
            }
            try {
                String detail = runOptionalScript(
                        target.row, caller, target.row.preScriptId(), "pre", BuildRelease.PRE_SCRIPT_FAILED, variables);
                log.target(target.row, BuildReleaseStepKind.PRE_SCRIPT, BuildReleaseStepStatus.SUCCEEDED, detail);
            } catch (ReleaseFailure failed) {
                log.target(
                        target.row,
                        BuildReleaseStepKind.PRE_SCRIPT,
                        BuildReleaseStepStatus.FAILED,
                        failed.code + ": " + failed.getMessage());
                target.fail(failed.code, failed.getMessage());
            } catch (RuntimeException unexpected) {
                String detail = bounded(unexpected);
                log.target(
                        target.row,
                        BuildReleaseStepKind.PRE_SCRIPT,
                        BuildReleaseStepStatus.FAILED,
                        BuildRelease.INTERNAL + ": " + detail);
                target.fail(BuildRelease.INTERNAL, detail);
            }
        });
    }

    /**
     * Pulls each artifact once and pushes it to every target still healthy. A pull failure is shared - the
     * runner or the artifact is gone - so it finishes every remaining target with that code and stops.
     */
    private void pushArtifacts(
            BuildReleaseBatch batch,
            Principal caller,
            BuildRun run,
            List<TargetRun> targets,
            List<BuildArtifact> artifacts,
            StepLog log) {
        String runDirectory = BuildArtifacts.runDirectory(batch.configId().toString(), run.buildNo());
        for (BuildArtifact artifact : artifacts) {
            List<TargetRun> active =
                    targets.stream().filter(target -> !target.finished).toList();
            if (active.isEmpty()) {
                return;
            }
            // Between files, never mid-file: a push already in flight joined in the previous iteration, so
            // every target now holds whole artifacts only. Anything the operator asked to stop ends here.
            if (cancelGate(batch, targets, log)) {
                return;
            }
            Pulled pulled;
            try {
                pulled = pull(batch, caller, run, runDirectory + "/" + artifact.name());
            } catch (ReleaseFailure failed) {
                log.shared(
                        BuildReleaseStepKind.PULL,
                        BuildReleaseStepStatus.FAILED,
                        failed.code + ": " + failed.getMessage());
                failAll(batch, active, log, failed.code, failed.getMessage());
                return;
            }
            log.shared(
                    BuildReleaseStepKind.PULL,
                    BuildReleaseStepStatus.SUCCEEDED,
                    artifact.name() + " (" + pulled.sizeBytes() + " bytes)");
            try {
                parallel(active, target -> {
                    try {
                        capture(target.row, artifact, caller, batch, log);
                        push(target.row, caller, pulled, artifact.name());
                        target.deliveredCount++;
                        target.deliveredBytes += pulled.sizeBytes();
                        log.target(
                                target.row,
                                BuildReleaseStepKind.PUSH,
                                BuildReleaseStepStatus.SUCCEEDED,
                                artifact.name() + " (" + pulled.sizeBytes() + " bytes)");
                    } catch (ReleaseFailure failed) {
                        log.target(
                                target.row,
                                BuildReleaseStepKind.PUSH,
                                BuildReleaseStepStatus.FAILED,
                                failed.code + ": " + failed.getMessage());
                        target.fail(failed.code, failed.getMessage());
                    } catch (RuntimeException unexpected) {
                        String detail = bounded(unexpected);
                        log.target(
                                target.row,
                                BuildReleaseStepKind.PUSH,
                                BuildReleaseStepStatus.FAILED,
                                BuildRelease.INTERNAL + ": " + detail);
                        target.fail(BuildRelease.INTERNAL, detail);
                    }
                });
            } finally {
                spool.discard(pulled.destination());
            }
        }
    }

    /** Runs every surviving target's post script; a failure changes that target's terminal, not the batch's. */
    /**
     * Takes back the backups whose release has outlived its retention window.
     *
     * <p>The window is the release's own configuration's retention days, because the backup is part of what
     * the release kept: the artifacts and the old content of the files it replaced share one lifetime.
     *
     * <p>It runs before the room is asked for, because a spool full of expired backups is a spool that
     * would refuse a release that fits perfectly well once they are gone. And a backup is never taken back
     * by spool pressure alone: inside its window it is protected, and it is the window that takes it, not
     * the disk.
     */
    private void sweepExpiredBackups(TenantId tenant, Instant now) {
        Map<UUID, List<BuildReleaseFile>> byRelease = new LinkedHashMap<>();
        for (BuildReleaseFile file : files.forTenant(tenant)) {
            byRelease.computeIfAbsent(file.batchId(), _ -> new ArrayList<>()).add(file);
        }
        for (Map.Entry<UUID, List<BuildReleaseFile>> entry : byRelease.entrySet()) {
            UUID batchId = entry.getKey();
            BuildReleaseBatch batch = releases.findBatch(tenant, batchId).orElse(null);
            if (batch == null) {
                continue;
            }
            int retentionDays = configs.find(tenant, batch.configId())
                    .map(BuildConfig::retentionDays)
                    .orElse(0);
            Instant expiresAt = batch.requestedAt().plus(Duration.ofDays(Math.max(0, retentionDays)));
            if (expiresAt.isAfter(now)) {
                continue;
            }
            files.clear(tenant, batchId, now);
            backups.discardRelease(batchId);
        }
    }

    /**
     * Takes the target's own copy of one file before the release overwrites it.
     *
     * <p>This is why a rollback is possible at all, and it is why a release pays for a pull per file per
     * target: the old bytes exist nowhere else once the new ones land. A file that was not there is not a
     * failure - it is the other half of the model, and a rollback removes such a file rather than
     * restoring it.
     *
     * <p>Anything else is a failure of the release. A machine whose current content cannot be read is a
     * machine the platform is about to overwrite blind, and it refuses to do that: "the files went out and
     * nothing can bring them back" is the one outcome an operator cannot discover later.
     */
    private void capture(
            BuildRelease target, BuildArtifact artifact, Principal caller, BuildReleaseBatch batch, StepLog log) {
        String relative = target.targetPathOf(artifact.name());
        Instant now = clock.instant();
        // The room is checked before the pull, because the size of the old content is only known once it
        // has arrived - and a backup that was taken and then had to be thrown away is a file the release
        // overwrote with nothing kept.
        if (artifact.sizeKnown() && !backups.hasRoomFor(artifact.sizeBytes())) {
            throw new ReleaseFailure(
                    BuildRelease.SPOOL_INSUFFICIENT,
                    "there is not enough room on the control plane to keep the current content of " + artifact.name());
        }
        Path ground = backups.groundFor(batch.id(), target.id(), relative);
        try {
            String transferId = UUID.randomUUID().toString();
            Pulled pulled = pullFile.pull(
                    caller,
                    target.tenant(),
                    target.targetAgentId(),
                    new FilePull(transferId, target.rootId(), relative, ground),
                    now);
            if (!backups.hasRoomFor(0L)) {
                // The ground filled up while the file was coming in. The copy is taken back rather than
                // left behind: a backup nobody can keep is not a backup.
                spool.discard(ground);
                throw new ReleaseFailure(
                        BuildRelease.SPOOL_INSUFFICIENT,
                        "there is not enough room on the control plane to keep the current content of "
                                + artifact.name());
            }
            files.capture(new BuildReleaseFile(
                    UUID.randomUUID(),
                    target.tenant(),
                    batch.id(),
                    target.id(),
                    relative,
                    BuildReleaseFileAction.REPLACED,
                    pulled.sha256().toHex(),
                    pulled.sizeBytes(),
                    backups.referenceFor(batch.id(), target.id(), relative),
                    BuildReleaseFileRollbackState.PENDING,
                    now,
                    null));
            log.target(
                    target,
                    BuildReleaseStepKind.CAPTURE,
                    BuildReleaseStepStatus.SUCCEEDED,
                    artifact.name() + " (" + pulled.sizeBytes() + " bytes kept)");
            recordCapture(target, relative, pulled.sizeBytes(), caller, now);
        } catch (FileTransferRejectedException absent) {
            if (absent.code() != ErrorCode.NO_SUCH_FILE) {
                // Every other answer means the old content exists but could not be read (a link, a
                // directory, a path this agent will not touch). Overwriting it would be a change nobody
                // could take back, so the release fails this target before the push instead.
                log.target(
                        target,
                        BuildReleaseStepKind.CAPTURE,
                        BuildReleaseStepStatus.FAILED,
                        absent.code() + ": " + absent.getMessage());
                throw new ReleaseFailure(
                        BuildRelease.CAPTURE_FAILED,
                        "the current content of " + artifact.name() + " could not be kept: " + absent.getMessage());
            }
            // The target does not have this file: the release is about to create it, and a rollback removes
            // it again. Nothing is kept, because there was nothing there.
            files.capture(new BuildReleaseFile(
                    UUID.randomUUID(),
                    target.tenant(),
                    batch.id(),
                    target.id(),
                    relative,
                    BuildReleaseFileAction.CREATED,
                    null,
                    0L,
                    null,
                    BuildReleaseFileRollbackState.PENDING,
                    now,
                    null));
            log.target(
                    target,
                    BuildReleaseStepKind.CAPTURE,
                    BuildReleaseStepStatus.SUCCEEDED,
                    artifact.name() + " (created by this release)");
        } catch (AgentUnreachableException lost) {
            log.target(
                    target,
                    BuildReleaseStepKind.CAPTURE,
                    BuildReleaseStepStatus.FAILED,
                    BuildRelease.TARGET_UNREACHABLE + ": " + lost.getMessage());
            throw new ReleaseFailure(
                    BuildRelease.TARGET_UNREACHABLE,
                    "the target did not answer for the current content of " + artifact.name() + ": "
                            + lost.getMessage());
        }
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

    /**
     * The room the backups of this release will need, asked before the first byte moves.
     *
     * <p>The estimate is the size of the artifacts times the number of targets times three - one copy to
     * keep, two to leave room for what the retention window still holds - plus the largest single artifact,
     * which is the working position a pull or a push needs while it moves. It is an upper bound on purpose:
     * a release that would not fit must be refused before a machine has been touched.
     *
     * <p>A manifest that carries no byte counts cannot produce this estimate. Such a release is measured as
     * it goes instead, and the check still happens - it simply happens per file rather than up front.
     */
    private void checkBackupBudget(
            BuildReleaseBatch batch, List<BuildArtifact> artifacts, int targetCount, StepLog log) {
        long total = 0L;
        long largest = 0L;
        for (BuildArtifact artifact : artifacts) {
            if (!artifact.sizeKnown()) {
                return;
            }
            total += artifact.sizeBytes();
            largest = Math.max(largest, artifact.sizeBytes());
        }
        long budget = total * targetCount * 3L + largest;
        if (!backups.hasRoomFor(budget)) {
            throw new ReleaseFailure(
                    BuildRelease.SPOOL_INSUFFICIENT,
                    "the control plane has no room for the " + targetCount + " backup copies this release needs");
        }
    }

    private void runPostScripts(
            BuildReleaseBatch batch, Principal caller, BuildRun run, List<TargetRun> targets, StepLog log) {
        List<TargetRun> pending =
                targets.stream().filter(target -> !target.finished).toList();
        parallel(pending, target -> {
            Map<String, String> variables = variables(batch, run, target.row);
            if (target.row.postScriptId() == null) {
                log.target(
                        target.row,
                        BuildReleaseStepKind.POST_SCRIPT,
                        BuildReleaseStepStatus.SKIPPED,
                        "no post script configured");
                return;
            }
            try {
                String detail = runOptionalScript(
                        target.row,
                        caller,
                        target.row.postScriptId(),
                        "post",
                        BuildRelease.POST_SCRIPT_FAILED,
                        variables);
                log.target(target.row, BuildReleaseStepKind.POST_SCRIPT, BuildReleaseStepStatus.SUCCEEDED, detail);
            } catch (ReleaseFailure failed) {
                log.target(
                        target.row,
                        BuildReleaseStepKind.POST_SCRIPT,
                        BuildReleaseStepStatus.FAILED,
                        failed.code + ": " + failed.getMessage());
                target.fail(failed.code, failed.getMessage());
            } catch (RuntimeException unexpected) {
                String detail = bounded(unexpected);
                log.target(
                        target.row,
                        BuildReleaseStepKind.POST_SCRIPT,
                        BuildReleaseStepStatus.FAILED,
                        BuildRelease.INTERNAL + ": " + detail);
                target.fail(BuildRelease.INTERNAL, detail);
            }
        });
    }

    private void finishBatch(BuildReleaseBatch batch, List<TargetRun> targets) {
        List<BuildRelease> current = releases.targets(batch.tenant(), batch.id());
        int succeeded = 0;
        int failed = 0;
        int artifactCount = 0;
        long artifactBytes = 0;
        for (BuildRelease target : current) {
            if (target.status() == BuildReleaseStatus.SUCCEEDED) {
                succeeded++;
            } else if (target.status() == BuildReleaseStatus.FAILED) {
                failed++;
            }
            artifactCount += target.artifactCount();
            artifactBytes += target.artifactBytes();
        }
        int cancelled = current.size() - succeeded - failed;
        BuildReleaseBatchStatus status = statusOf(succeeded, failed, cancelled);
        String reason = status == BuildReleaseBatchStatus.FAILED ? BuildReleaseBatch.TARGETS_FAILED : null;
        String detail =
                status == BuildReleaseBatchStatus.FAILED ? failed + " of " + current.size() + " targets failed" : null;
        finish.finishBatch(
                batch.tenant(),
                batch.id(),
                status,
                succeeded,
                failed,
                artifactCount,
                artifactBytes,
                reason,
                detail,
                clock.instant());
        events.publishEvent(new PipelineProgressEvent("RELEASE:" + batch.id()));
    }

    private static BuildReleaseBatchStatus statusOf(int succeeded, int failed, int cancelled) {
        int total = succeeded + failed + cancelled;
        if (succeeded == total) {
            return BuildReleaseBatchStatus.SUCCEEDED;
        }
        if (failed == total) {
            return BuildReleaseBatchStatus.FAILED;
        }
        if (succeeded == 0 && cancelled > 0) {
            // Nothing landed: the operator's stop is the single honest terminal. A cancellation with any
            // success is a PARTIAL instead - those machines really hold the artifacts.
            return BuildReleaseBatchStatus.CANCELLED;
        }
        return BuildReleaseBatchStatus.PARTIAL;
    }

    /**
     * Finishes every target that is still running with one shared failure, then the batch.
     *
     * <p>Used when the cause is not per target: the runner is gone, the manifest is unreadable, or the driver
     * could not start. Targets that already have a terminal keep it - the same compare-and-set the store uses.
     * Only a row this call actually ended gets a finish step, so a second failure cannot append a second one.
     */
    private void failAll(BuildReleaseBatch batch, List<TargetRun> targets, StepLog log, String code, String detail) {
        for (TargetRun target : targets) {
            target.fail(code, detail);
        }
        List<BuildRelease> current = releases.targets(batch.tenant(), batch.id());
        int succeeded = 0;
        int failed = 0;
        int artifactCount = 0;
        long artifactBytes = 0;
        for (BuildRelease target : current) {
            if (target.status() == BuildReleaseStatus.SUCCEEDED) {
                succeeded++;
            } else if (target.status() == BuildReleaseStatus.FAILED) {
                failed++;
            }
            artifactCount += target.artifactCount();
            artifactBytes += target.artifactBytes();
        }
        BuildReleaseBatchStatus status = statusOf(succeeded, failed, current.size() - succeeded - failed);
        finish.finishBatch(
                batch.tenant(),
                batch.id(),
                status,
                succeeded,
                failed,
                artifactCount,
                artifactBytes,
                status == BuildReleaseBatchStatus.FAILED ? code : null,
                status == BuildReleaseBatchStatus.FAILED ? detail : null,
                clock.instant());
        events.publishEvent(new PipelineProgressEvent("RELEASE:" + batch.id()));
    }

    /**
     * Ends every still-running target at the boundary the caller chose, and says whether a stop was seen.
     *
     * <p>The store is the truth, not a local latch: the cancel route can run on another instance, so the flag
     * is read at each boundary. A target that already reached a terminal keeps it - the compare-and-set in
     * the store is the final arbiter. The batch is left RUNNING here; {@link #finishBatch} derives its terminal
     * from the target rows once every driver path has joined, so a cancel in the last microsecond still ends
     * with the honest counts.
     */
    private boolean cancelGate(BuildReleaseBatch batch, List<TargetRun> work, StepLog log) {
        if (!releases.cancelRequested(batch.tenant(), batch.id())) {
            return false;
        }
        for (TargetRun target : work) {
            if (target.finished) {
                continue;
            }
            target.cancel();
            if (target.cancelled) {
                log.target(
                        target.row(),
                        BuildReleaseStepKind.FINISH,
                        BuildReleaseStepStatus.SUCCEEDED,
                        "stopped at a step boundary after " + target.deliveredCount + " artifacts");
            }
        }
        return true;
    }

    private Map<String, String> variables(BuildReleaseBatch batch, BuildRun run, BuildRelease target) {
        Map<String, String> variables = new LinkedHashMap<>();
        variables.put(VAR_RELEASE_ID, batch.id().toString());
        variables.put(VAR_RUN_ID, run.id().toString());
        variables.put(VAR_CONFIG_ID, batch.configId().toString());
        variables.put(VAR_BUILD_NO, Long.toString(run.buildNo()));
        variables.put(VAR_TARGET_PATH, target.targetPath());
        return variables;
    }

    /**
     * Reads the run's manifest and refuses a release that has nothing to ship.
     *
     * <p>The missing case is reported as a refusal with {@code INVALID_REQUEST}: the agent's file root
     * answers an absent file that way (a missing root is also that code, and the root is the one this
     * platform configured). Anything else - a capability that vanished, a size over the deployment's
     * ceiling - keeps its own reason.
     */
    private List<BuildArtifact> readManifest(BuildReleaseBatch batch, Principal caller, BuildRun run, StepLog log) {
        String path = BuildArtifacts.manifestPath(batch.configId().toString(), run.buildNo());
        String transferId = UUID.randomUUID().toString();
        Path destination = spool.allocateDownload(transferId);
        Pulled pulled;
        try {
            pulled = pullFile.pullFromRunner(
                    caller,
                    batch.tenant(),
                    run.runnerId(),
                    new FilePull(transferId, BuildArtifacts.ROOT_ID, path, destination),
                    clock.instant());
        } catch (AgentUnreachableException lost) {
            ReleaseFailure failed =
                    new ReleaseFailure(BuildRelease.RUNNER_LOST, "the runner did not answer: " + lost.getMessage());
            log.shared(
                    BuildReleaseStepKind.PULL, BuildReleaseStepStatus.FAILED, failed.code + ": " + failed.getMessage());
            throw failed;
        } catch (FileTransferRejectedException refused) {
            ReleaseFailure failed;
            if (refused.code() == ErrorCode.NOT_SUPPORTED) {
                failed = new ReleaseFailure(
                        BuildRelease.RUNNER_LOST, "the runner no longer serves files: " + refused.getMessage());
            } else if (refused.code() == ErrorCode.INVALID_REQUEST || refused.code() == ErrorCode.NO_SUCH_FILE) {
                // NO_SUCH_FILE is the precise answer a current agent gives; INVALID_REQUEST is what an
                // agent that predates the code says for the same absence, and the manifest path is fixed by
                // the platform, so no other refusal can arrive here.
                failed = new ReleaseFailure(
                        BuildRelease.MANIFEST_MISSING,
                        "no artifact manifest at " + path + " on the runner: " + refused.getMessage());
            } else {
                failed = new ReleaseFailure(
                        BuildRelease.PULL_FAILED, "the manifest could not be pulled: " + refused.getMessage());
            }
            log.shared(
                    BuildReleaseStepKind.PULL, BuildReleaseStepStatus.FAILED, failed.code + ": " + failed.getMessage());
            throw failed;
        }
        try {
            List<BuildArtifact> artifacts = BuildArtifacts.parse(Files.readString(pulled.destination()));
            log.shared(
                    BuildReleaseStepKind.PULL,
                    BuildReleaseStepStatus.SUCCEEDED,
                    BuildArtifacts.MANIFEST_NAME + " (" + pulled.sizeBytes() + " bytes)");
            return artifacts;
        } catch (IOException | IllegalArgumentException unreadable) {
            ReleaseFailure failed = new ReleaseFailure(
                    BuildRelease.MANIFEST_INVALID, "the artifact manifest is not readable: " + unreadable.getMessage());
            log.shared(
                    BuildReleaseStepKind.PULL, BuildReleaseStepStatus.FAILED, failed.code + ": " + failed.getMessage());
            throw failed;
        } finally {
            spool.discard(pulled.destination());
        }
    }

    private Pulled pull(BuildReleaseBatch batch, Principal caller, BuildRun run, String path) {
        String transferId = UUID.randomUUID().toString();
        Path destination = spool.allocateDownload(transferId);
        try {
            return pullFile.pullFromRunner(
                    caller,
                    batch.tenant(),
                    run.runnerId(),
                    new FilePull(transferId, BuildArtifacts.ROOT_ID, path, destination),
                    clock.instant());
        } catch (AgentUnreachableException lost) {
            throw new ReleaseFailure(BuildRelease.RUNNER_LOST, "the runner did not answer: " + lost.getMessage());
        } catch (FileTransferRejectedException refused) {
            if (refused.code() == ErrorCode.NOT_SUPPORTED) {
                throw new ReleaseFailure(
                        BuildRelease.RUNNER_LOST, "the runner no longer serves files: " + refused.getMessage());
            }
            throw new ReleaseFailure(
                    BuildRelease.PULL_FAILED, "artifact " + path + " could not be pulled: " + refused.getMessage());
        }
    }

    private void push(BuildRelease target, Principal caller, Pulled pulled, String artifactName) {
        String transferId = UUID.randomUUID().toString();
        byte[] content;
        try {
            content = Files.readAllBytes(pulled.destination());
        } catch (IOException unreadable) {
            throw new ReleaseFailure(
                    BuildRelease.PUSH_FAILED,
                    "artifact " + artifactName + " could not be read for pushing: " + unreadable.getMessage());
        }
        try {
            // The transfer itself belongs to asset-operations, so the bytes cross its internal door under the
            // operator who asked for this release.
            pushFile.push(
                    caller,
                    target.tenant(),
                    target.targetAgentId(),
                    UUID.fromString(transferId),
                    target.rootId(),
                    target.targetPathOf(artifactName),
                    pulled.sizeBytes(),
                    pulled.sha256().toHex(),
                    target.replaceExisting(),
                    clock.instant(),
                    content);
        } catch (AgentUnreachableException lost) {
            throw new ReleaseFailure(
                    BuildRelease.TARGET_UNREACHABLE, "the target did not answer: " + lost.getMessage());
        } catch (RuntimeException refused) {
            throw new ReleaseFailure(
                    BuildRelease.PUSH_FAILED,
                    "artifact " + artifactName + " could not be pushed: " + refused.getMessage());
        }
    }

    private String runOptionalScript(
            BuildRelease target,
            Principal caller,
            UUID scriptId,
            String phase,
            String failureCode,
            Map<String, String> variables) {
        if (scriptId == null) {
            return null;
        }
        ScriptRunOutcome outcome;
        try {
            outcome =
                    runScript.run(caller, scriptId, target.targetAgentId(), variables, Map.of(), null, clock.instant());
        } catch (AgentUnreachableException lost) {
            throw new ReleaseFailure(
                    BuildRelease.TARGET_UNREACHABLE,
                    "the target did not answer for the " + phase + " script: " + lost.getMessage());
        } catch (RuntimeException refused) {
            throw new ReleaseFailure(
                    failureCode, "the " + phase + " script " + scriptId + " was refused: " + refused.getMessage());
        }
        ScriptRun scriptRun = outcome.run();
        if (scriptRun.status() != ScriptRunStatus.COMPLETED) {
            throw new ReleaseFailure(
                    failureCode,
                    "the " + phase + " script " + scriptId + " ended " + scriptRun.status()
                            + (scriptRun.exitCode() == null ? "" : " with exit " + scriptRun.exitCode()));
        }
        return scriptDetail(phase, scriptId, scriptRun, outcome.result());
    }

    /**
     * What a script step records: the exit code, the two output digests and byte counts, and the two
     * honesty flags. The text itself stays on the command channel's side of the boundary.
     */
    private static String scriptDetail(String phase, UUID scriptId, ScriptRun run, CommandResult result) {
        StringBuilder out = new StringBuilder();
        out.append(phase).append(" script ").append(scriptId).append(" exit ").append(run.exitCode());
        if (result != null) {
            out.append(", stdout ")
                    .append(result.stdoutBytes())
                    .append("B sha256:")
                    .append(shortDigest(result.stdoutSha256()));
            out.append(", stderr ")
                    .append(result.stderrBytes())
                    .append("B sha256:")
                    .append(shortDigest(result.stderrSha256()));
            if (result.truncated()) {
                out.append(", stdout truncated");
            }
            if (result.outputIncomplete()) {
                out.append(", output incomplete");
            }
        }
        return StepLog.stepDetail(out.toString());
    }

    private static String shortDigest(OpaqueBytes digest) {
        String hex = digest.toHex();
        return hex.length() <= 12 ? hex : hex.substring(0, 12) + "...";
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

    /** A bounded, single-line sentence for the row's {@code failure_detail}. */
    private static String bounded(RuntimeException failure) {
        String message = failure.getMessage() == null
                ? failure.getClass().getSimpleName()
                : failure.getClass().getSimpleName() + ": " + failure.getMessage();
        String cleaned = message.replaceAll("\\p{Cntrl}", " ");
        return cleaned.length() <= BuildRelease.MAX_DETAIL_CHARS
                ? cleaned
                : cleaned.substring(0, BuildRelease.MAX_DETAIL_CHARS);
    }
}
