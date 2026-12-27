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
import com.lightningpom.core.build.BuildArtifact;
import com.lightningpom.core.build.BuildConfigNotFoundException;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseBatchStatus;
import com.lightningpom.core.build.BuildReleaseStepKind;
import com.lightningpom.core.build.BuildReleaseStepStatus;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildRunNotFoundException;
import com.lightningpom.core.build.BuildRunStatus;
import com.lightningpom.core.port.FilePullGateway.Pulled;
import com.lightningpom.core.security.Principal;
import com.lightningpom.pipeline.client.TransferSpool;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.build.BuildRelease;
import com.lightningpom.pipeline.core.build.BuildReleaseStepStore;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import com.lightningpom.pipeline.core.usecase.FinishBuildReleaseUseCase;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.springframework.context.ApplicationEventPublisher;

/** The fan-out orchestration of {@link BuildReleaseRunner}: pre scripts, artifact pushes, post scripts and terminals. */
final class BuildReleaseShipper {

    @FunctionalInterface
    interface Parallelizer {
        void run(List<TargetRun> targets, Consumer<TargetRun> action);
    }

    private static final System.Logger LOG = System.getLogger(BuildReleaseShipper.class.getName());

    private final BuildConfigStore configs;
    private final com.lightningpom.core.build.BuildRunStore runs;
    private final BuildReleaseStore releases;
    private final FinishBuildReleaseUseCase finish;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final BuildReleaseTargetIO io;
    private final BuildReleasePreflight preflight;
    private final Parallelizer parallelizer;
    private final BuildReleaseStepStore steps;
    private final TransferSpool spool;
    private final BuildReleaseTargetIO.CaptureRecorder recorder;

    @SuppressWarnings("PMD.ExcessiveParameterList")
    BuildReleaseShipper(
            BuildConfigStore configs,
            com.lightningpom.core.build.BuildRunStore runs,
            BuildReleaseStore releases,
            FinishBuildReleaseUseCase finish,
            ApplicationEventPublisher events,
            Clock clock,
            BuildReleaseTargetIO io,
            BuildReleasePreflight preflight,
            Parallelizer parallelizer,
            BuildReleaseStepStore steps,
            TransferSpool spool,
            BuildReleaseTargetIO.CaptureRecorder recorder) {
        this.configs = configs;
        this.runs = runs;
        this.releases = releases;
        this.finish = finish;
        this.events = events;
        this.clock = clock;
        this.io = io;
        this.preflight = preflight;
        this.parallelizer = parallelizer;
        this.steps = steps;
        this.spool = spool;
        this.recorder = recorder;
    }

    void ship(BuildReleaseBatch batch, List<BuildRelease> targets, Principal caller) {
        TenantId tenant = batch.tenant();
        StepLog log = new StepLog(steps, batch, clock);
        List<TargetRun> work = targets.stream()
                .map(row -> new TargetRun(finish, row, log, clock))
                .toList();
        try {
            configs.find(tenant, batch.configId())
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

            preflight.sweepExpiredBackups(tenant, clock.instant());
            List<BuildArtifact> artifacts = preflight.readManifest(batch, caller, run, log);
            preflight.checkBackupBudget(artifacts, work.size());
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
            finishBatch(batch);
        } catch (ReleaseFailure failed) {
            failAll(batch, work, failed.code, failed.getMessage());
        } catch (RuntimeException unexpected) {
            LOG.log(
                    System.Logger.Level.ERROR,
                    "build release " + batch.id() + " of run " + batch.runId() + " failed unexpectedly",
                    unexpected);
            failAll(batch, work, BuildRelease.INTERNAL, BuildReleaseTargetIO.bounded(unexpected));
        }
    }

    /** Runs every target's pre script; a failure finishes that target and leaves the others alone. */
    void runPreScripts(BuildReleaseBatch batch, Principal caller, BuildRun run, List<TargetRun> targets, StepLog log) {
        List<TargetRun> pending =
                targets.stream().filter(target -> !target.finished).toList();
        parallelizer.run(pending, target -> {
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
                String detail = io.runOptionalScript(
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
                String detail = BuildReleaseTargetIO.bounded(unexpected);
                log.target(
                        target.row,
                        BuildReleaseStepKind.PRE_SCRIPT,
                        BuildReleaseStepStatus.FAILED,
                        BuildRelease.INTERNAL + ": " + detail);
                target.fail(BuildRelease.INTERNAL, detail);
            }
        });
    }

    /** Pulls each artifact once and pushes it to every target still healthy. */
    void pushArtifacts(
            BuildReleaseBatch batch,
            Principal caller,
            BuildRun run,
            List<TargetRun> targets,
            List<BuildArtifact> artifacts,
            StepLog log) {
        String runDirectory = com.lightningpom.core.build.BuildArtifacts.runDirectory(
                batch.configId().toString(), run.buildNo());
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
                pulled = io.pull(batch, caller, run, runDirectory + "/" + artifact.name());
            } catch (ReleaseFailure failed) {
                log.shared(
                        BuildReleaseStepKind.PULL,
                        BuildReleaseStepStatus.FAILED,
                        failed.code + ": " + failed.getMessage());
                failAll(batch, active, failed.code, failed.getMessage());
                return;
            }
            log.shared(
                    BuildReleaseStepKind.PULL,
                    BuildReleaseStepStatus.SUCCEEDED,
                    artifact.name() + " (" + pulled.sizeBytes() + " bytes)");
            try {
                parallelizer.run(active, target -> {
                    try {
                        io.capture(target.row, artifact, caller, batch, log, recorder);
                        io.push(target.row, caller, pulled, artifact.name());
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
                        String detail = BuildReleaseTargetIO.bounded(unexpected);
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
    void runPostScripts(BuildReleaseBatch batch, Principal caller, BuildRun run, List<TargetRun> targets, StepLog log) {
        List<TargetRun> pending =
                targets.stream().filter(target -> !target.finished).toList();
        parallelizer.run(pending, target -> {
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
                String detail = io.runOptionalScript(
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
                String detail = BuildReleaseTargetIO.bounded(unexpected);
                log.target(
                        target.row,
                        BuildReleaseStepKind.POST_SCRIPT,
                        BuildReleaseStepStatus.FAILED,
                        BuildRelease.INTERNAL + ": " + detail);
                target.fail(BuildRelease.INTERNAL, detail);
            }
        });
    }

    void finishBatch(BuildReleaseBatch batch) {
        BuildReleaseTally.Value tally = BuildReleaseTally.of(releases, batch);
        int total = tally.succeeded() + tally.failed();
        int cancelled = tally.total() - total;
        BuildReleaseBatchStatus status = statusOf(tally.succeeded(), tally.failed(), cancelled);
        String reason = status == BuildReleaseBatchStatus.FAILED ? BuildReleaseBatch.TARGETS_FAILED : null;
        String detail = status == BuildReleaseBatchStatus.FAILED
                ? tally.failed() + " of " + (total + cancelled) + " targets failed"
                : null;
        finish.finishBatch(
                batch.tenant(),
                batch.id(),
                status,
                tally.succeeded(),
                tally.failed(),
                tally.artifactCount(),
                tally.artifactBytes(),
                reason,
                detail,
                clock.instant());
        events.publishEvent(new PipelineProgressEvent("RELEASE:" + batch.id()));
    }

    static BuildReleaseBatchStatus statusOf(int succeeded, int failed, int cancelled) {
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

    /** Finishes every target that is still running with one shared failure, then the batch. */
    void failAll(BuildReleaseBatch batch, List<TargetRun> targets, String code, String detail) {
        for (TargetRun target : targets) {
            target.fail(code, detail);
        }
        BuildReleaseTally.Value tally = BuildReleaseTally.of(releases, batch);
        BuildReleaseBatchStatus status =
                statusOf(tally.succeeded(), tally.failed(), tally.total() - tally.succeeded() - tally.failed());
        finish.finishBatch(
                batch.tenant(),
                batch.id(),
                status,
                tally.succeeded(),
                tally.failed(),
                tally.artifactCount(),
                tally.artifactBytes(),
                status == BuildReleaseBatchStatus.FAILED ? code : null,
                status == BuildReleaseBatchStatus.FAILED ? detail : null,
                clock.instant());
        events.publishEvent(new PipelineProgressEvent("RELEASE:" + batch.id()));
    }

    /** Ends every still-running target at the boundary the caller chose, and says whether a stop was seen. */
    boolean cancelGate(BuildReleaseBatch batch, List<TargetRun> work, StepLog log) {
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

    Map<String, String> variables(BuildReleaseBatch batch, BuildRun run, BuildRelease target) {
        Map<String, String> variables = new LinkedHashMap<>();
        variables.put(BuildReleaseRunner.VAR_RELEASE_ID, batch.id().toString());
        variables.put(BuildReleaseRunner.VAR_RUN_ID, run.id().toString());
        variables.put(BuildReleaseRunner.VAR_CONFIG_ID, batch.configId().toString());
        variables.put(BuildReleaseRunner.VAR_BUILD_NO, Long.toString(run.buildNo()));
        variables.put(BuildReleaseRunner.VAR_TARGET_PATH, target.targetPath());
        return variables;
    }
}
