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
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.build.BuildReleaseFileRollbackState;
import com.lightningpom.core.build.BuildReleaseRollback;
import com.lightningpom.core.build.BuildReleaseRollbackStatus;
import com.lightningpom.core.build.BuildReleaseRollbackStore;
import com.lightningpom.core.build.BuildReleaseStepKind;
import com.lightningpom.core.build.BuildReleaseStepStatus;
import com.lightningpom.core.concurrency.BoundedContextExecutor;
import com.lightningpom.core.port.FileDeleteGateway;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.core.port.ReleaseBackupStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.Principal;
import com.lightningpom.pipeline.core.build.BuildRelease;
import com.lightningpom.pipeline.core.build.BuildReleaseFile;
import com.lightningpom.pipeline.core.build.BuildReleaseFileStore;
import com.lightningpom.pipeline.core.build.BuildReleaseStepStore;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import com.lightningpom.pipeline.core.port.ReleaseFilePusher;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import org.springframework.stereotype.Component;

/**
 * Puts a release's files back, one machine at a time.
 *
 * <p>The undo is the reverse of the release: the files it replaced are pushed back with the content that
 * was kept, and the files it created are removed. The order is reversed too - the last thing the release
 * wrote is the first thing the rollback takes back - because a file that replaced another one may have
 * replaced the very file the rollback is about to restore.
 *
 * <p>One target failing does not stop the others, and one file failing inside a target does not stop that
 * target's remaining files: what a rollback is for is putting as much back as can be put back, and the
 * operator reads the per-target answer afterwards. The row each file carries moves from pending to rolled
 * back as the work happens, so a rollback that was interrupted says exactly which files are already back.
 *
 * <p>Work runs on a virtual thread so the request that asked for it can answer 202 immediately.
 */
@Component
public final class BuildReleaseRollbackRunner implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger(BuildReleaseRollbackRunner.class.getName());

    private final BuildReleaseStore releases;
    private final BuildReleaseFileStore files;
    private final BuildReleaseRollbackStore rollbacks;
    private final ReleaseBackupStore backups;
    private final BuildReleaseStepStore steps;
    private final ReleaseFilePusher pushFile;
    private final FileDeleteGateway deleteFile;
    private final AgentStore agents;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    /** Rollbacks are rare and machine-bound; eight undo drivers at once is far past any normal fleet. */
    private static final int MAX_CONCURRENT_ROLLBACKS = 8;

    /**
     * The undo driver, carrying the request MDC into the worker through the shared executor; a submission
     * refused after shutdown is what lets {@link #dispatch} write the terminal row instead of leaving it RUNNING.
     */
    private final BoundedContextExecutor executor = new BoundedContextExecutor(
            Executors.newThreadPerTaskExecutor(
                    Thread.ofVirtual().name("build-rollback-", 0).factory()),
            MAX_CONCURRENT_ROLLBACKS);

    private final Clock clock;

    public BuildReleaseRollbackRunner(
            BuildReleaseStore releases,
            BuildReleaseFileStore files,
            BuildReleaseRollbackStore rollbacks,
            ReleaseBackupStore backups,
            BuildReleaseStepStore steps,
            ReleaseFilePusher pushFile,
            FileDeleteGateway deleteFile,
            AgentStore agents,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            Clock clock) {
        this.releases = releases;
        this.files = files;
        this.rollbacks = rollbacks;
        this.backups = backups;
        this.steps = steps;
        this.pushFile = pushFile;
        this.deleteFile = deleteFile;
        this.agents = agents;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.clock = clock;
    }

    /** Starts the work; the caller answers 202 with the row this just wrote. */
    public void dispatch(BuildReleaseRollback rollback, Principal caller) {
        // A row that is not there is not a rollback to run: the caller's 202 named a row, and a driver
        // that woke up without one would be undoing nothing while reporting it had started.
        if (rollbacks.find(rollback.tenant(), rollback.id()).isEmpty()) {
            return;
        }
        try {
            executor.execute(PermissionContext.capture(() -> undo(rollback, caller)));
        } catch (RejectedExecutionException _) {
            // The row was written before the caller heard 202; a driver that will never run must not leave
            // it RUNNING. The terminal says the platform refused to start, the same answer the release
            // driver gives when its own executor is gone.
            rollbacks.finish(
                    rollback.tenant(),
                    rollback.id(),
                    BuildReleaseRollbackStatus.FAILED,
                    0,
                    rollback.targetCount(),
                    "ROLLBACK_NOT_STARTED",
                    "the platform is shutting down",
                    clock.instant());
        }
    }

    /**
     * Ends the undo executor when the application context closes. A rollback in flight is interrupted rather
     * than waited for: every file it already put back says so on its own row, so the interrupted attempt is
     * readable rather than merely lost. Spring calls this because the bean is {@link AutoCloseable}.
     */
    @Override
    public void close() {
        // shutdownNow keeps the interrupt-now contract above; the shared executor offers both endings.
        executor.shutdownNow();
    }

    /**
     * The whole undo, synchronously. Package-private so a test drives the orchestration without racing a
     * thread whose only observable is a row.
     */
    void undo(BuildReleaseRollback rollback, Principal caller) {
        TenantId tenant = rollback.tenant();
        List<UUID> selected = rollbacks.targetIds(tenant, rollback.id());
        if (selected.isEmpty()) {
            rollbacks.finish(
                    tenant,
                    rollback.id(),
                    BuildReleaseRollbackStatus.FAILED,
                    0,
                    rollback.targetCount(),
                    "TARGETS_MISSING",
                    "the rollback target mapping is missing",
                    clock.instant());
            return;
        }
        Set<UUID> wanted = Set.copyOf(selected);
        Map<UUID, BuildRelease> targets = new LinkedHashMap<>();
        for (BuildRelease target : releases.targets(tenant, rollback.batchId())) {
            targets.put(target.id(), target);
        }

        Map<UUID, List<BuildReleaseFile>> pending = new LinkedHashMap<>();
        for (BuildReleaseFile file : files.forBatch(tenant, rollback.batchId())) {
            if (!wanted.contains(file.targetId()) || file.rollbackState() != BuildReleaseFileRollbackState.PENDING) {
                continue;
            }
            pending.computeIfAbsent(file.targetId(), _ -> new ArrayList<>()).add(file);
        }

        int succeeded = 0;
        int failed = 0;
        for (Map.Entry<UUID, List<BuildReleaseFile>> entry : pending.entrySet()) {
            BuildRelease target = targets.get(entry.getKey());
            if (target == null) {
                // A captured file whose target row is gone: the release it belonged to was deleted, and
                // there is no machine to put anything back on.
                failed++;
                continue;
            }
            if (undoTarget(rollback, target, entry.getValue(), caller)) {
                succeeded++;
            } else {
                failed++;
            }
        }

        // A target that changed nothing has nothing to undo, and it counts as a success: the operator asked
        // for it to be back the way it was, and it never left.
        int untouched = Math.max(0, selected.size() - pending.size());
        succeeded += untouched;

        BuildReleaseRollbackStatus status = statusOf(succeeded, failed);
        rollbacks.finish(
                tenant,
                rollback.id(),
                status,
                succeeded,
                failed,
                status == BuildReleaseRollbackStatus.FAILED ? "TARGETS_FAILED" : null,
                status == BuildReleaseRollbackStatus.FAILED
                        ? failed + " of " + rollback.targetCount() + " targets could not be taken back"
                        : null,
                clock.instant());
    }

    /**
     * Takes one target's files back.
     *
     * @return true when every file of this target went back
     */
    private boolean undoTarget(
            BuildReleaseRollback rollback, BuildRelease target, List<BuildReleaseFile> pending, Principal caller) {
        boolean complete = true;
        List<BuildReleaseFile> reversed = new ArrayList<>(pending).reversed();
        for (BuildReleaseFile file : reversed) {
            try {
                if (file.restorable()) {
                    restore(rollback, target, file, caller);
                } else {
                    remove(rollback, target, file, caller);
                }
                files.markRollback(
                        rollback.tenant(),
                        rollback.batchId(),
                        target.id(),
                        file.relativePath(),
                        BuildReleaseFileRollbackState.ROLLED_BACK,
                        clock.instant());
            } catch (RuntimeException failed) {
                // One file that cannot go back does not stop the rest of this target: what the operator
                // wants is as much back as can be back.
                complete = false;
                files.markRollback(
                        rollback.tenant(),
                        rollback.batchId(),
                        target.id(),
                        file.relativePath(),
                        BuildReleaseFileRollbackState.ROLLBACK_FAILED,
                        clock.instant());
                LOG.log(
                        System.Logger.Level.WARNING,
                        "release " + rollback.batchId() + " could not take " + file.relativePath() + " back on "
                                + target.id(),
                        failed);
            }
        }
        return complete;
    }

    /** Puts the old content back where the release overwrote it. */
    private void restore(BuildReleaseRollback rollback, BuildRelease target, BuildReleaseFile file, Principal caller) {
        Path source = backups.resolve(file.backupPath());
        long size;
        try {
            size = Files.size(source);
        } catch (IOException unreadable) {
            throw new IllegalStateException("the kept content of " + file.relativePath() + " is no longer readable: "
                    + unreadable.getMessage());
        }
        byte[] content;
        try {
            content = Files.readAllBytes(source);
        } catch (IOException unreadable) {
            throw new IllegalStateException("the kept content of " + file.relativePath() + " could not be read back: "
                    + unreadable.getMessage());
        }
        // The transfer itself belongs to asset-operations - it holds the ledger, the audit pair and the room
        // check - so the bytes cross its internal door under the operator who asked for this rollback.
        pushFile.push(
                caller,
                target.tenant(),
                target.targetAgentId(),
                UUID.randomUUID(),
                target.rootId(),
                file.relativePath(),
                size,
                file.oldSha256(),
                true,
                clock.instant(),
                content);
        steps.append(
                rollback.tenant(),
                rollback.batchId(),
                target.id(),
                BuildReleaseStepKind.PUSH,
                BuildReleaseStepStatus.SUCCEEDED,
                file.relativePath() + " (" + size + " bytes restored)",
                clock.instant());
    }

    /** Removes a file the release created, which is what undoing it means. */
    private void remove(BuildReleaseRollback rollback, BuildRelease target, BuildReleaseFile file, Principal caller) {
        AgentRecord agent = agents.findById(target.tenant(), target.targetAgentId())
                .orElseThrow(() -> new IllegalStateException("the target " + target.targetAgentId() + " is gone"));
        try {
            deleteFile.delete(agent, new FileDeleteGateway.FileDelete(target.rootId(), file.relativePath()));
        } catch (FileTransferRejectedException refused) {
            throw new IllegalStateException(
                    "the target refused to remove " + file.relativePath() + ": " + refused.getMessage());
        }
        steps.append(
                rollback.tenant(),
                rollback.batchId(),
                target.id(),
                BuildReleaseStepKind.DELETE,
                BuildReleaseStepStatus.SUCCEEDED,
                file.relativePath() + " removed",
                clock.instant());
        // The chain names the file that is gone: a deletion leaves nothing behind to look at, so the event
        // is the only record that it ever existed.
        try {
            unitOfWork.run(() -> {
                audit.append(AuditEvent.of(
                        target.tenant(),
                        caller.id(),
                        "file.delete",
                        AuditTargets.AGENT + target.targetAgentId(),
                        AuditDetails.of("path", file.relativePath()),
                        clock.instant()));
                return null;
            });
        } catch (RuntimeException notRecorded) {
            LOG.log(
                    System.Logger.Level.WARNING,
                    "the removal of " + file.relativePath() + " did not reach the chain",
                    notRecorded);
        }
    }

    private static BuildReleaseRollbackStatus statusOf(int succeeded, int failed) {
        if (failed == 0) {
            return BuildReleaseRollbackStatus.SUCCEEDED;
        }
        if (succeeded == 0) {
            return BuildReleaseRollbackStatus.FAILED;
        }
        return BuildReleaseRollbackStatus.PARTIAL;
    }
}
