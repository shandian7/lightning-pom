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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildArtifact;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseStepKind;
import com.lightningpom.core.build.BuildReleaseStepStatus;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.FilePullGateway.FilePull;
import com.lightningpom.core.port.FilePullGateway.Pulled;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.core.port.ReleaseBackupStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.pipeline.client.PullFileUseCase;
import com.lightningpom.pipeline.client.TransferSpool;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.build.BuildRelease;
import com.lightningpom.pipeline.core.build.BuildReleaseFile;
import com.lightningpom.pipeline.core.build.BuildReleaseFileStore;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import com.lightningpom.protocol.ErrorCode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The pre-flight half of {@link BuildReleaseRunner}: retention sweeps, backup budgets and the artifact manifest. */
final class BuildReleasePreflight {

    private final BuildConfigStore configs;
    private final BuildReleaseStore releases;
    private final BuildReleaseFileStore files;
    private final ReleaseBackupStore backups;
    private final PullFileUseCase pullFile;
    private final TransferSpool spool;
    private final Clock clock;

    BuildReleasePreflight(
            BuildConfigStore configs,
            BuildReleaseStore releases,
            BuildReleaseFileStore files,
            ReleaseBackupStore backups,
            PullFileUseCase pullFile,
            TransferSpool spool,
            Clock clock) {
        this.configs = configs;
        this.releases = releases;
        this.files = files;
        this.backups = backups;
        this.pullFile = pullFile;
        this.spool = spool;
        this.clock = clock;
    }

    void sweepExpiredBackups(TenantId tenant, Instant now) {
        Map<UUID, List<BuildReleaseFile>> byRelease = new LinkedHashMap<>();
        for (BuildReleaseFile file : files.forTenant(tenant)) {
            byRelease
                    .computeIfAbsent(file.batchId(), _ -> new java.util.ArrayList<>())
                    .add(file);
        }
        for (Map.Entry<UUID, List<BuildReleaseFile>> entry : byRelease.entrySet()) {
            UUID batchId = entry.getKey();
            BuildReleaseBatch batch = releases.findBatch(tenant, batchId).orElse(null);
            if (batch == null) {
                continue;
            }
            int retentionDays = configs.find(tenant, batch.configId())
                    .map(com.lightningpom.pipeline.core.build.BuildConfig::retentionDays)
                    .orElse(0);
            Instant expiresAt = batch.requestedAt().plus(Duration.ofDays(Math.max(0, retentionDays)));
            if (expiresAt.isAfter(now)) {
                continue;
            }
            files.clear(tenant, batchId, now);
            backups.discardRelease(batchId);
        }
    }

    void checkBackupBudget(List<BuildArtifact> artifacts, int targetCount) {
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

    List<BuildArtifact> readManifest(BuildReleaseBatch batch, Principal caller, BuildRun run, StepLog log) {
        String path = com.lightningpom.core.build.BuildArtifacts.manifestPath(
                batch.configId().toString(), run.buildNo());
        String transferId = UUID.randomUUID().toString();
        Path destination = spool.allocateDownload(transferId);
        Pulled pulled;
        try {
            pulled = pullFile.pullFromRunner(
                    caller,
                    batch.tenant(),
                    run.runnerId(),
                    new FilePull(transferId, com.lightningpom.core.build.BuildArtifacts.ROOT_ID, path, destination),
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
            List<BuildArtifact> artifacts =
                    com.lightningpom.core.build.BuildArtifacts.parse(Files.readString(pulled.destination()));
            log.shared(
                    BuildReleaseStepKind.PULL,
                    BuildReleaseStepStatus.SUCCEEDED,
                    com.lightningpom.core.build.BuildArtifacts.MANIFEST_NAME + " (" + pulled.sizeBytes() + " bytes)");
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
}
