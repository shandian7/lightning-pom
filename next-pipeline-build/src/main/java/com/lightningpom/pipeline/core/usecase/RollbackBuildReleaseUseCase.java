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
package com.lightningpom.pipeline.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.build.BuildConfigNotFoundException;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseFileRollbackState;
import com.lightningpom.core.build.BuildReleaseRollback;
import com.lightningpom.core.build.BuildReleaseRollbackStatus;
import com.lightningpom.core.build.BuildReleaseRollbackStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.port.ReleaseBackupStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.build.BuildRelease;
import com.lightningpom.pipeline.core.build.BuildReleaseFile;
import com.lightningpom.pipeline.core.build.BuildReleaseFileStore;
import com.lightningpom.pipeline.core.build.BuildReleaseRefusedException;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import java.nio.file.Files;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Files an operator's request to take a release's files back.
 *
 * <p>This use case touches no machine. It decides whether the undo may happen, writes the row that says it
 * is happening and writes one audit event; the driver that actually puts the old content back is what
 * touches the machines. The split is the same shape the cancel has, and it is the reason a REST request
 * can never claim a file went back when it did not.
 *
 * <p>Two refusals carry the weight here. A release whose backups are gone is refused outright, with the
 * missing files named: a rollback that would half-happen is worse than one that did not start, because the
 * operator has to know which machines are now in which state. And a request that names its targets has to
 * echo them back, so that "roll this back" cannot be one click away from "roll those three machines back"
 * on a screen where the targets are small.
 *
 * <p>Authorization is {@link Action#MANAGE_RELEASE_ROLLBACK}, its own action rather than a corner of
 * {@code MANAGE_BUILDS}: it undoes a write on a customer's machine rather than making one.
 */
public final class RollbackBuildReleaseUseCase {

    public static final Action ACTION = Action.MANAGE_RELEASE_ROLLBACK;

    public static final String VERB = "build.release.rollback";

    private final BuildReleaseStore releases;
    private final BuildReleaseFileStore files;
    private final BuildReleaseRollbackStore rollbacks;
    private final ReleaseBackupStore backups;
    private final BuildConfigStore configs;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public RollbackBuildReleaseUseCase(
            BuildReleaseStore releases,
            BuildReleaseFileStore files,
            BuildReleaseRollbackStore rollbacks,
            ReleaseBackupStore backups,
            BuildConfigStore configs,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        this.releases = releases;
        this.files = files;
        this.rollbacks = rollbacks;
        this.backups = backups;
        this.configs = configs;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    /**
     * The operator's request: which targets, and the echo that proves they meant them.
     *
     * @param targetIds the targets to take back; empty means every target of the release
     * @param confirm the target ids, comma separated, in the order they were asked for
     */
    public record RollbackRequest(List<UUID> targetIds, String confirm) {

        public RollbackRequest {
            targetIds = targetIds == null ? List.of() : List.copyOf(targetIds);
        }
    }

    /**
     * @return the rollback row as it stands when the request is filed
     * @throws BuildReleaseRefusedException when the release is missing, still running, or cannot be undone
     */
    public BuildReleaseRollback rollback(
            Principal caller, TenantId tenant, UUID batchId, RollbackRequest request, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);

        BuildReleaseBatch batch = releases.findBatch(tenant, batchId)
                .orElseThrow(() -> new BuildReleaseRefusedException(
                        BuildReleaseRefusedException.Reason.NO_SUCH_RELEASE,
                        "no release " + batchId + " in this tenant"));
        // The action grant alone does not say which configurations this caller may act on. The same
        // BUILD_CONFIG row check CancelBuildRun makes applies here: a custom role limited to some configs
        // must not take back a release of a config outside its scope.
        BuildConfig config = configs.find(tenant, batch.configId())
                .orElseThrow(() -> new BuildConfigNotFoundException(
                        "no build configuration " + batch.configId() + " in this tenant"));
        RoleBasedAuthorizer.requireRow(
                caller, ACTION, ResourceType.BUILD_CONFIG, tenant, config.id(), config.createdBy());
        if (!batch.status().isTerminal()) {
            throw new BuildReleaseRefusedException(
                    BuildReleaseRefusedException.Reason.RELEASE_STILL_RUNNING,
                    "release " + batchId + " is still running; wait for it to finish before taking it back");
        }

        List<BuildRelease> targets = releases.targets(tenant, batchId);
        List<UUID> wanted = resolveTargets(targets, request);
        requireEcho(wanted, request);

        List<BuildReleaseFile> captured = files.forBatch(tenant, batchId);
        boolean pending = captured.stream()
                .filter(file -> wanted.contains(file.targetId()))
                .anyMatch(file -> file.rollbackState() == BuildReleaseFileRollbackState.PENDING);
        if (!pending) {
            // Nothing is left to undo. A rollback that reported success without having undone anything
            // would be the one answer an operator cannot check.
            throw new BuildReleaseRefusedException(
                    BuildReleaseRefusedException.Reason.NOTHING_TO_ROLL_BACK,
                    "release " + batchId + " has nothing left to take back");
        }
        List<String> missing = missingBackups(captured, wanted);
        if (!missing.isEmpty()) {
            // The whole rollback is refused, not just the files that are gone. A rollback that undid half a
            // release would leave the operator with two machines in two states and no record of which is
            // which.
            throw new BuildReleaseRefusedException(
                    BuildReleaseRefusedException.Reason.ROLLBACK_BACKUP_EXPIRED,
                    "the backups of " + missing.size() + " file(s) are gone: " + String.join(", ", missing));
        }

        BuildReleaseRollback rollback = new BuildReleaseRollback(
                UUID.randomUUID(),
                tenant,
                batchId,
                BuildReleaseRollbackStatus.RUNNING,
                wanted.size(),
                0,
                0,
                caller.id(),
                now,
                null,
                null,
                null);

        Integer written = unitOfWork.run(() -> {
            if (!rollbacks.createRunning(rollback, wanted)) {
                return 0;
            }
            // Counts only: the operator can read the captured files for the "which"; the chain keeps the
            // "who". The paths of a customer's machine are not what this event is for.
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    VERB,
                    AuditTargets.RELEASE + batchId,
                    AuditDetails.of(
                            "count", Integer.toString(wanted.size()),
                            "files", Integer.toString(captured.size())),
                    now));
            return 1;
        });
        if (written == null || written == 0) {
            throw new BuildReleaseRefusedException(
                    BuildReleaseRefusedException.Reason.ALREADY_ROLLING_BACK,
                    "a rollback of release " + batchId + " is already running");
        }
        return rollback;
    }

    /**
     * The rollback history of one release, newest first.
     *
     * <p>Reading is not the same authority as undoing: a release may be read by anyone who may read the
     * build domain ({@link Action#READ_BUILDS}), while taking it back is its own action.
     */
    public PageResult<BuildReleaseRollback> history(
            Principal caller, TenantId tenant, UUID batchId, PageRequest request) {
        RoleBasedAuthorizer.require(caller, Action.READ_BUILDS, tenant);
        return rollbacks.pageRecentForBatch(tenant, batchId, request);
    }

    /**
     * The targets the request asks for: the ones it named, or every target of the release.
     *
     * <p>A target this release never shipped to is a refusal rather than a silent drop. An operator who
     * asks for a machine that is not in the release has mistyped something, and quietly undoing less than
     * they asked for is the answer that leaves them believing the machine was covered.
     */
    private static List<UUID> resolveTargets(List<BuildRelease> targets, RollbackRequest request) {
        LinkedHashSet<UUID> asked = new LinkedHashSet<>(request.targetIds());
        if (asked.isEmpty()) {
            return targets.stream().map(BuildRelease::id).toList();
        }
        List<UUID> known = targets.stream().map(BuildRelease::id).toList();
        for (UUID id : asked) {
            if (!known.contains(id)) {
                throw new BuildReleaseRefusedException(
                        BuildReleaseRefusedException.Reason.UNKNOWN_TARGETS, "release has no target " + id);
            }
        }
        return List.copyOf(asked);
    }

    /**
     * The echo: the target ids, comma separated, in the order they were asked for.
     *
     * <p>This is the confirmation a destructive action needs, and it is deliberately mechanical: the
     * operator has to say which machines, not merely that they mean it. A request that carries the wrong
     * echo is refused before anything is written.
     */
    private static void requireEcho(List<UUID> wanted, RollbackRequest request) {
        String echo = wanted.stream().map(UUID::toString).collect(Collectors.joining(","));
        if (!echo.equals(request.confirm() == null ? "" : request.confirm().trim())) {
            throw new BuildReleaseRefusedException(
                    BuildReleaseRefusedException.Reason.CONFIRM_MISMATCH,
                    "the confirmation does not name the targets that were asked for");
        }
    }

    /**
     * The captured files whose old content is no longer on the ground.
     *
     * <p>Only the replaced files can be missing: a created file has no backup, and its rollback is a
     * deletion rather than a restoration.
     */
    private List<String> missingBackups(List<BuildReleaseFile> captured, List<UUID> wanted) {
        List<String> missing = new ArrayList<>();
        for (BuildReleaseFile file : captured) {
            if (!wanted.contains(file.targetId())
                    || !file.restorable()
                    || file.rollbackState() != BuildReleaseFileRollbackState.PENDING) {
                continue;
            }
            if (!Files.isRegularFile(backups.resolve(file.backupPath()))) {
                missing.add(file.relativePath());
            }
        }
        return missing;
    }
}
