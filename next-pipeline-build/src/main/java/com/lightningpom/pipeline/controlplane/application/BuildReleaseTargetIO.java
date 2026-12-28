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

import com.lightningpom.core.build.BuildArtifact;
import com.lightningpom.core.build.BuildArtifacts;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseFileRollbackState;
import com.lightningpom.core.build.BuildReleaseStepKind;
import com.lightningpom.core.build.BuildReleaseStepStatus;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.FilePullGateway.FilePull;
import com.lightningpom.core.port.FilePullGateway.Pulled;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.core.port.ReleaseBackupStore;
import com.lightningpom.core.script.ScriptRun;
import com.lightningpom.core.script.ScriptRunStatus;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.usecase.ScriptRunOutcome;
import com.lightningpom.pipeline.client.PullFileUseCase;
import com.lightningpom.pipeline.client.RunScriptUseCase;
import com.lightningpom.pipeline.client.TransferSpool;
import com.lightningpom.pipeline.core.build.BuildRelease;
import com.lightningpom.pipeline.core.build.BuildReleaseFile;
import com.lightningpom.pipeline.core.build.BuildReleaseFileAction;
import com.lightningpom.pipeline.core.build.BuildReleaseFileStore;
import com.lightningpom.protocol.CommandResult;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.OpaqueBytes;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** The per-target file half of {@link BuildReleaseRunner}: manifests, captures, pulls, pushes and scripts. */
final class BuildReleaseTargetIO {

    @FunctionalInterface
    interface CaptureRecorder {
        void record(BuildRelease target, String relative, long sizeBytes, Principal caller, Instant now);
    }

    private final BuildReleaseFileStore files;
    private final ReleaseBackupStore backups;
    private final PullFileUseCase pullFile;
    private final com.lightningpom.pipeline.core.port.ReleaseFilePusher pushFile;
    private final RunScriptUseCase runScript;
    private final TransferSpool spool;
    private final Clock clock;

    BuildReleaseTargetIO(
            BuildReleaseFileStore files,
            ReleaseBackupStore backups,
            PullFileUseCase pullFile,
            com.lightningpom.pipeline.core.port.ReleaseFilePusher pushFile,
            RunScriptUseCase runScript,
            TransferSpool spool,
            Clock clock) {
        this.files = files;
        this.backups = backups;
        this.pullFile = pullFile;
        this.pushFile = pushFile;
        this.runScript = runScript;
        this.spool = spool;
        this.clock = clock;
    }

    void capture(
            BuildRelease target,
            BuildArtifact artifact,
            Principal caller,
            BuildReleaseBatch batch,
            StepLog log,
            CaptureRecorder recorder) {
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
            recorder.record(target, relative, pulled.sizeBytes(), caller, now);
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
    Pulled pull(BuildReleaseBatch batch, Principal caller, BuildRun run, String path) {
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

    void push(BuildRelease target, Principal caller, Pulled pulled, String artifactName) {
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

    String runOptionalScript(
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
    static String scriptDetail(String phase, UUID scriptId, ScriptRun run, CommandResult result) {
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

    static String bounded(RuntimeException failure) {
        String message = failure.getMessage() == null
                ? failure.getClass().getSimpleName()
                : failure.getClass().getSimpleName() + ": " + failure.getMessage();
        String cleaned = message.replaceAll("\\p{Cntrl}", " ");
        return cleaned.length() <= BuildRelease.MAX_DETAIL_CHARS
                ? cleaned
                : cleaned.substring(0, BuildRelease.MAX_DETAIL_CHARS);
    }

    static String shortDigest(OpaqueBytes digest) {
        String hex = digest.toHex();
        return hex.length() <= 12 ? hex : hex.substring(0, 12) + "...";
    }
}
