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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseBatchStatus;
import com.lightningpom.core.build.BuildReleaseFileRollbackState;
import com.lightningpom.core.build.BuildReleaseRollback;
import com.lightningpom.core.build.BuildReleaseRollbackStatus;
import com.lightningpom.core.build.BuildReleaseRollbackStore;
import com.lightningpom.core.build.BuildReleaseStatus;
import com.lightningpom.core.port.ReleaseBackupStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.build.BuildRelease;
import com.lightningpom.pipeline.core.build.BuildReleaseFile;
import com.lightningpom.pipeline.core.build.BuildReleaseFileAction;
import com.lightningpom.pipeline.core.build.BuildReleaseFileStore;
import com.lightningpom.pipeline.core.build.BuildReleaseRefusedException;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * A rollback is filed, not performed: the use case decides whether the undo may happen, writes the row
 * that says it is happening and audits the counts.
 */
class RollbackBuildReleaseUseCaseTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant NOW = Instant.parse("2026-11-17T09:00:00Z");
    private static final Principal OPERATOR = new Principal("operator-1", TENANT, Set.of(Role.OPERATOR));
    private static final Principal OBSERVER = new Principal("observer-1", TENANT, Set.of(Role.OBSERVER));
    private static final UnitOfWork DIRECT = new UnitOfWork() {
        @Override
        public <T> T run(Supplier<T> work) {
            return work.get();
        }
    };

    private static final UUID BATCH = UUID.randomUUID();
    private static final UUID CONFIG = UUID.randomUUID();
    private static final UUID RUN = UUID.randomUUID();
    private static final AgentId TARGET = AgentId.random();
    private static final AgentId TARGET_TWO = AgentId.random();

    /**
     * The action grant says the caller may roll releases back; it does not say which configurations. A custom
     * role limited to other configuration ids must be refused by the same BUILD_CONFIG row check the build-run
     * cancellation path uses.
     */
    @Test
    void aCallerOutsideTheConfigurationsRowScopeCannotTakeTheReleaseBack() {
        World world = new World();
        world.release(terminalBatch());
        world.target(targetRow(TARGET));
        world.captured(replaced(TARGET, "apps/widget/artifact-0-app.jar"));

        Map<ResourceType, ResolvedScope> scopes = new EnumMap<>(ResourceType.class);
        for (ResourceType type : ResourceType.values()) {
            scopes.put(type, ResolvedScope.all());
        }
        scopes.put(ResourceType.BUILD_CONFIG, new ResolvedScope(false, false, Set.of(UUID.randomUUID())));
        PermissionContext.set(new PermissionSnapshot(
                RoleBasedAuthorizer.grantsOf(Role.OPERATOR), Set.of(), Set.of(), scopes, false, List.of()));
        try {
            assertThrows(
                    com.lightningpom.core.security.RowScopeDeniedException.class,
                    () -> world.useCase()
                            .rollback(
                                    OPERATOR,
                                    TENANT,
                                    BATCH,
                                    new RollbackBuildReleaseUseCase.RollbackRequest(
                                            List.of(TARGET.value()),
                                            TARGET.value().toString()),
                                    NOW));
        } finally {
            PermissionContext.clear();
        }
    }

    @Test
    void aRollbackIsFiledWithTheTargetsItNamesAndAuditedOnce() {
        World world = new World();
        world.release(terminalBatch());
        world.target(targetRow(TARGET));
        world.target(targetRow(TARGET_TWO));
        world.captured(replaced(TARGET, "apps/widget/artifact-0-app.jar"));

        String echo = TARGET.value() + "," + TARGET_TWO.value();
        BuildReleaseRollback rollback = world.useCase()
                .rollback(
                        OPERATOR,
                        TENANT,
                        BATCH,
                        new RollbackBuildReleaseUseCase.RollbackRequest(
                                List.of(TARGET.value(), TARGET_TWO.value()), echo),
                        NOW);

        assertEquals(BuildReleaseRollbackStatus.RUNNING, rollback.status());
        assertEquals(2, rollback.targetCount(), "the two targets the request named are the two it rolls back");
        assertEquals(
                List.of(TARGET.value(), TARGET_TWO.value()),
                world.rollbacks.targetIds(TENANT, rollback.id()),
                "the exact target selection is persisted with the rollback");
        assertEquals(1, world.rollbacks.rows.size());
        assertEquals(
                1,
                world.recorder.events.stream()
                        .filter(event -> event.action().equals("build.release.rollback"))
                        .count(),
                "the request reaches the chain once");
    }

    @Test
    void namingNoTargetMeansEveryTargetOfTheRelease() {
        World world = new World();
        world.release(terminalBatch());
        world.target(targetRow(TARGET));
        world.target(targetRow(TARGET_TWO));
        world.captured(replaced(TARGET, "apps/widget/artifact-0-app.jar"));

        BuildReleaseRollback rollback = world.useCase()
                .rollback(
                        OPERATOR,
                        TENANT,
                        BATCH,
                        new RollbackBuildReleaseUseCase.RollbackRequest(
                                List.of(), TARGET.value() + "," + TARGET_TWO.value()),
                        NOW);

        assertEquals(2, rollback.targetCount(), "no target named means every target of the release");
    }

    @Test
    void aSubsetIsPersistedWithoutTheOtherTargets() {
        World world = new World();
        world.release(terminalBatch());
        world.target(targetRow(TARGET));
        world.target(targetRow(TARGET_TWO));
        world.captured(replaced(TARGET, "apps/widget/artifact-0-app.jar"));
        world.captured(replaced(TARGET_TWO, "apps/widget/artifact-0-app.jar"));

        BuildReleaseRollback rollback = world.useCase()
                .rollback(
                        OPERATOR,
                        TENANT,
                        BATCH,
                        new RollbackBuildReleaseUseCase.RollbackRequest(
                                List.of(TARGET.value()), TARGET.value().toString()),
                        NOW);

        assertEquals(1, rollback.targetCount());
        assertEquals(List.of(TARGET.value()), world.rollbacks.targetIds(TENANT, rollback.id()));
    }

    @Test
    void theConfirmationHasToNameTheTargetsThatWereAskedFor() {
        World world = new World();
        world.release(terminalBatch());
        world.target(targetRow(TARGET));
        world.captured(replaced(TARGET, "apps/widget/artifact-0-app.jar"));

        BuildReleaseRefusedException refused = assertThrows(
                BuildReleaseRefusedException.class,
                () -> world.useCase()
                        .rollback(
                                OPERATOR,
                                TENANT,
                                BATCH,
                                new RollbackBuildReleaseUseCase.RollbackRequest(
                                        List.of(TARGET.value()), "something-else"),
                                NOW));

        assertEquals(BuildReleaseRefusedException.Reason.CONFIRM_MISMATCH, refused.reason());
        assertTrue(world.rollbacks.rows.isEmpty(), "a refused request writes no row");
    }

    @Test
    void aTargetThisReleaseNeverShippedToIsRefusedRatherThanDropped() {
        World world = new World();
        world.release(terminalBatch());
        world.target(targetRow(TARGET));
        world.captured(replaced(TARGET, "apps/widget/artifact-0-app.jar"));
        UUID stranger = UUID.randomUUID();

        BuildReleaseRefusedException refused = assertThrows(
                BuildReleaseRefusedException.class,
                () -> world.useCase()
                        .rollback(
                                OPERATOR,
                                TENANT,
                                BATCH,
                                new RollbackBuildReleaseUseCase.RollbackRequest(List.of(stranger), stranger.toString()),
                                NOW));

        assertEquals(BuildReleaseRefusedException.Reason.UNKNOWN_TARGETS, refused.reason());
    }

    @Test
    void aRollbackWhoseBackupsAreGoneIsRefusedWithTheMissingFilesNamed() {
        World world = new World();
        world.release(terminalBatch());
        world.target(targetRow(TARGET));
        // The kept content is gone: the release's retention window took it, so the row is still there
        // and the bytes are not.
        world.backups.present = false;
        world.captured(replaced(TARGET, "apps/widget/artifact-0-app.jar"));

        BuildReleaseRefusedException refused = assertThrows(
                BuildReleaseRefusedException.class,
                () -> world.useCase()
                        .rollback(
                                OPERATOR,
                                TENANT,
                                BATCH,
                                new RollbackBuildReleaseUseCase.RollbackRequest(
                                        List.of(TARGET.value()), TARGET.value().toString()),
                                NOW));

        assertEquals(BuildReleaseRefusedException.Reason.ROLLBACK_BACKUP_EXPIRED, refused.reason());
        assertTrue(
                refused.getMessage().contains("apps/widget/artifact-0-app.jar"),
                "the message names what is missing: " + refused.getMessage());
    }

    @Test
    void aReleaseThatHasAlreadyBeenTakenBackHasNothingLeftToUndo() {
        World world = new World();
        world.release(terminalBatch());
        world.target(targetRow(TARGET));
        BuildReleaseFile already = replaced(TARGET, "apps/widget/artifact-0-app.jar");
        world.captured(new BuildReleaseFile(
                already.id(),
                already.tenant(),
                already.batchId(),
                already.targetId(),
                already.relativePath(),
                already.action(),
                already.oldSha256(),
                already.oldSizeBytes(),
                already.backupPath(),
                BuildReleaseFileRollbackState.ROLLED_BACK,
                already.capturedAt(),
                NOW));

        BuildReleaseRefusedException refused = assertThrows(
                BuildReleaseRefusedException.class,
                () -> world.useCase()
                        .rollback(
                                OPERATOR,
                                TENANT,
                                BATCH,
                                new RollbackBuildReleaseUseCase.RollbackRequest(
                                        List.of(TARGET.value()), TARGET.value().toString()),
                                NOW));

        assertEquals(BuildReleaseRefusedException.Reason.NOTHING_TO_ROLL_BACK, refused.reason());
    }

    @Test
    void aSecondRollbackOfTheSameReleaseIsRefused() {
        World world = new World();
        world.release(terminalBatch());
        world.target(targetRow(TARGET));
        world.captured(replaced(TARGET, "apps/widget/artifact-0-app.jar"));
        world.rollbacks.alreadyRunning = true;

        BuildReleaseRefusedException refused = assertThrows(
                BuildReleaseRefusedException.class,
                () -> world.useCase()
                        .rollback(
                                OPERATOR,
                                TENANT,
                                BATCH,
                                new RollbackBuildReleaseUseCase.RollbackRequest(
                                        List.of(TARGET.value()), TARGET.value().toString()),
                                NOW));

        assertEquals(BuildReleaseRefusedException.Reason.ALREADY_ROLLING_BACK, refused.reason());
    }

    @Test
    void aReleaseThatIsStillRunningCannotBeTakenBack() {
        World world = new World();
        world.release(runningBatch());
        world.target(targetRow(TARGET));

        BuildReleaseRefusedException refused = assertThrows(
                BuildReleaseRefusedException.class,
                () -> world.useCase()
                        .rollback(
                                OPERATOR,
                                TENANT,
                                BATCH,
                                new RollbackBuildReleaseUseCase.RollbackRequest(
                                        List.of(TARGET.value()), TARGET.value().toString()),
                                NOW));

        assertEquals(BuildReleaseRefusedException.Reason.RELEASE_STILL_RUNNING, refused.reason());
    }

    @Test
    void theObserverRoleMayNotTakeAReleaseBack() {
        World world = new World();
        world.release(terminalBatch());
        world.target(targetRow(TARGET));

        assertThrows(
                AuthorizationException.class,
                () -> world.useCase()
                        .rollback(
                                OBSERVER,
                                TENANT,
                                BATCH,
                                new RollbackBuildReleaseUseCase.RollbackRequest(
                                        List.of(TARGET.value()), TARGET.value().toString()),
                                NOW));
    }

    private static BuildReleaseBatch terminalBatch() {
        return new BuildReleaseBatch(
                BATCH,
                TENANT,
                CONFIG,
                RUN,
                BuildReleaseBatchStatus.SUCCEEDED,
                2,
                2,
                0,
                null,
                null,
                "operator-1",
                NOW,
                NOW,
                2,
                6L,
                null,
                null);
    }

    private static BuildReleaseBatch runningBatch() {
        return new BuildReleaseBatch(
                BATCH,
                TENANT,
                CONFIG,
                RUN,
                BuildReleaseBatchStatus.RUNNING,
                1,
                0,
                0,
                null,
                null,
                "operator-1",
                NOW,
                null,
                0,
                0L,
                null,
                null);
    }

    private static BuildRelease targetRow(AgentId agent) {
        return new BuildRelease(
                agent.value(),
                BATCH,
                TENANT,
                CONFIG,
                RUN,
                BuildReleaseStatus.SUCCEEDED,
                agent,
                "root",
                "apps/widget",
                true,
                null,
                null,
                "operator-1",
                NOW,
                NOW,
                NOW,
                1,
                3L,
                null,
                null);
    }

    private static BuildReleaseFile replaced(AgentId agent, String relativePath) {
        return new BuildReleaseFile(
                UUID.randomUUID(),
                TENANT,
                BATCH,
                agent.value(),
                relativePath,
                BuildReleaseFileAction.REPLACED,
                "a".repeat(64),
                3L,
                BATCH + "/" + agent.value() + "/" + relativePath,
                BuildReleaseFileRollbackState.PENDING,
                NOW,
                null);
    }

    /** Everything one case needs: the stores in memory, the ground on disk. */
    private static final class World {

        private final Recorder recorder = new Recorder();
        private final Releases releases = new Releases();
        private final Captured files = new Captured();
        private final Rollbacks rollbacks = new Rollbacks();
        private final Backups backups = new Backups();
        private final Configs configs = new Configs();

        private World() {
            backups.root =
                    Path.of(System.getProperty("java.io.tmpdir"), "lightningpom-rollback-test-" + UUID.randomUUID());
            backups.root.toFile().mkdirs();
        }

        private RollbackBuildReleaseUseCase useCase() {
            return new RollbackBuildReleaseUseCase(releases, files, rollbacks, backups, configs, recorder, DIRECT);
        }

        private void release(BuildReleaseBatch batch) {
            releases.batch = batch;
        }

        private void target(BuildRelease target) {
            releases.targets.add(target);
        }

        private void captured(BuildReleaseFile file) {
            files.rows.add(file);
            if (backups.present) {
                try {
                    Path ground = backups.resolve(file.backupPath());
                    Files.createDirectories(ground.getParent());
                    Files.writeString(ground, "old");
                } catch (IOException failed) {
                    throw new IllegalStateException("the fixture could not lay down the kept content", failed);
                }
            }
        }
    }

    private static final class Releases implements BuildReleaseStore {

        private BuildReleaseBatch batch;
        private final List<BuildRelease> targets = new ArrayList<>();

        @Override
        public boolean createRunning(BuildReleaseBatch batch, List<BuildRelease> targets) {
            return true;
        }

        @Override
        public Optional<BuildReleaseBatch> findBatch(TenantId tenant, UUID batchId) {
            return Optional.ofNullable(batch);
        }

        @Override
        public Optional<BuildReleaseBatch> findRunningForRun(TenantId tenant, UUID runId) {
            return Optional.empty();
        }

        @Override
        public boolean requestCancel(TenantId tenant, UUID batchId, Instant requestedAt) {
            return false;
        }

        @Override
        public boolean cancelRequested(TenantId tenant, UUID batchId) {
            return false;
        }

        @Override
        public List<BuildReleaseBatch> recentForRun(TenantId tenant, UUID runId, int limit) {
            return List.of();
        }

        @Override
        public List<BuildReleaseBatch> recentForConfig(TenantId tenant, UUID configId, int limit) {
            return List.of();
        }

        @Override
        public List<BuildRelease> targets(TenantId tenant, UUID batchId) {
            return targets;
        }

        @Override
        public Optional<BuildRelease> findTarget(TenantId tenant, UUID targetId) {
            return targets.stream().filter(row -> row.id().equals(targetId)).findFirst();
        }

        @Override
        public boolean startTarget(TenantId tenant, UUID targetId, Instant startedAt) {
            return true;
        }

        @Override
        public boolean finishTarget(
                TenantId tenant,
                UUID targetId,
                BuildReleaseStatus status,
                int artifactCount,
                long artifactBytes,
                String failureReason,
                String failureDetail,
                Instant finishedAt) {
            return true;
        }

        @Override
        public boolean finishBatch(
                TenantId tenant,
                UUID batchId,
                BuildReleaseBatchStatus status,
                int succeededCount,
                int failedCount,
                int artifactCount,
                long artifactBytes,
                String failureReason,
                String failureDetail,
                Instant finishedAt) {
            return true;
        }
    }

    private static final class Captured implements BuildReleaseFileStore {

        private final List<BuildReleaseFile> rows = new ArrayList<>();

        @Override
        public void capture(BuildReleaseFile file) {
            rows.add(file);
        }

        @Override
        public List<BuildReleaseFile> forBatch(TenantId tenant, UUID batchId) {
            return rows.stream().filter(row -> row.batchId().equals(batchId)).toList();
        }

        @Override
        public List<BuildReleaseFile> forTarget(TenantId tenant, UUID batchId, UUID targetId) {
            return rows.stream().filter(row -> row.targetId().equals(targetId)).toList();
        }

        @Override
        public List<BuildReleaseFile> forTenant(TenantId tenant) {
            return rows;
        }

        @Override
        public boolean markRollback(
                TenantId tenant,
                UUID batchId,
                UUID targetId,
                String relativePath,
                BuildReleaseFileRollbackState state,
                Instant at) {
            return true;
        }

        @Override
        public int clear(TenantId tenant, UUID batchId, Instant now) {
            int before = rows.size();
            rows.clear();
            return before;
        }
    }

    private static final class Rollbacks implements BuildReleaseRollbackStore {

        private final List<BuildReleaseRollback> rows = new ArrayList<>();
        private final Map<UUID, List<UUID>> targets = new HashMap<>();
        private boolean alreadyRunning;

        @Override
        public boolean createRunning(BuildReleaseRollback rollback, List<UUID> targetIds) {
            if (alreadyRunning) {
                return false;
            }
            rows.add(rollback);
            targets.put(rollback.id(), List.copyOf(targetIds));
            return true;
        }

        @Override
        public List<UUID> targetIds(TenantId tenant, UUID rollbackId) {
            return targets.getOrDefault(rollbackId, List.of());
        }

        @Override
        public Optional<BuildReleaseRollback> find(TenantId tenant, UUID rollbackId) {
            return rows.stream().filter(row -> row.id().equals(rollbackId)).findFirst();
        }

        @Override
        public List<BuildReleaseRollback> recentForBatch(TenantId tenant, UUID batchId, int limit) {
            return rows;
        }

        @Override
        public boolean finish(
                TenantId tenant,
                UUID rollbackId,
                BuildReleaseRollbackStatus status,
                int succeededCount,
                int failedCount,
                String failureReason,
                String failureDetail,
                Instant finishedAt) {
            return true;
        }
    }

    private static final class Backups implements ReleaseBackupStore {

        private Path root;
        private boolean present = true;

        @Override
        public Path groundFor(UUID releaseId, UUID targetId, String relativePath) {
            return root.resolve(releaseId.toString())
                    .resolve(targetId.toString())
                    .resolve(relativePath);
        }

        @Override
        public String referenceFor(UUID releaseId, UUID targetId, String relativePath) {
            return releaseId + "/" + targetId + "/" + relativePath;
        }

        @Override
        public Path resolve(String reference) {
            return root.resolve(reference);
        }

        @Override
        public boolean hasRoomFor(long bytes) {
            return true;
        }

        @Override
        public void discardRelease(UUID releaseId) {
            // Nothing to take back in a test.
        }

        /** Whether the kept content of one file is still there. */
        boolean holds(String reference) {
            return present && Files.isRegularFile(resolve(reference));
        }
    }

    private static final class Recorder implements AuditRecorder {
        private final List<AuditEvent> events = new ArrayList<>();

        @Override
        public void append(AuditEvent event) {
            events.add(event);
        }

        @Override
        public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
            return List.of();
        }

        @Override
        public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
            return List.of();
        }
    }

    /** One configuration per batch, owned by the operator, so the row check has something to read. */
    private static final class Configs implements BuildConfigStore {

        @Override
        public java.util.Optional<BuildConfig> find(TenantId tenant, UUID id) {
            return CONFIG.equals(id) ? java.util.Optional.of(config()) : java.util.Optional.empty();
        }

        @Override
        public java.util.Optional<BuildConfig> findById(UUID id) {
            return find(TENANT, id);
        }

        @Override
        public java.util.Optional<BuildConfig> findByName(TenantId tenant, String name) {
            return java.util.Optional.empty();
        }

        @Override
        public void create(BuildConfig config) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean update(BuildConfig config, Instant expectedUpdatedAt) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean delete(TenantId tenant, UUID id) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<BuildConfig> list(TenantId tenant) {
            return List.of();
        }

        @Override
        public List<BuildConfig> listByRepository(TenantId tenant, UUID repositoryId) {
            return List.of();
        }

        private static BuildConfig config() {
            return new BuildConfig(
                    CONFIG,
                    TENANT,
                    "release-app",
                    UUID.randomUUID(),
                    "main",
                    "./build.sh",
                    com.lightningpom.core.build.BuildType.SHELL,
                    null,
                    null,
                    List.of("dist/app.jar"),
                    7,
                    NOW,
                    "operator-1",
                    NOW,
                    "operator-1",
                    null,
                    false);
        }
    }
}
