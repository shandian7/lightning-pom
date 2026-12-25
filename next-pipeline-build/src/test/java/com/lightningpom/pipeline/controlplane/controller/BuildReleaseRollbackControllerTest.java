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
package com.lightningpom.pipeline.controlplane.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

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
import com.lightningpom.core.build.BuildType;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.port.ReleaseBackupStore;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.build.BuildRelease;
import com.lightningpom.pipeline.core.build.BuildReleaseFile;
import com.lightningpom.pipeline.core.build.BuildReleaseFileAction;
import com.lightningpom.pipeline.core.build.BuildReleaseFileStore;
import com.lightningpom.pipeline.core.build.BuildReleaseRefusedException;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import com.lightningpom.pipeline.core.usecase.RollbackBuildReleaseUseCase;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/** The flat rollback door: 202 with the running row, and the echo is enforced before anything is written. */
class BuildReleaseRollbackControllerTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant NOW = Instant.parse("2026-11-17T09:00:00Z");
    private static final Principal OPERATOR = new Principal("operator-1", TENANT, Set.of(Role.OPERATOR));
    private static final UnitOfWork DIRECT = new UnitOfWork() {
        @Override
        public <T> T run(Supplier<T> work) {
            return work.get();
        }
    };

    @Test
    void aWrongEchoIsRefusedBeforeAnyRowIsWritten(@TempDir Path dir) throws IOException {
        Fixture fixture = new Fixture(dir);
        fixture.release("S");
        fixture.captured("S", "apps/replaced.txt");

        BuildReleaseRefusedException refused = assertThrows(
                BuildReleaseRefusedException.class,
                () -> fixture.controller()
                        .rollback(
                                OPERATOR,
                                fixture.batch.id().toString(),
                                new BuildReleaseRollbackController.RollbackBody(
                                        List.of(fixture.target.id()), "some other machine")));

        assertEquals(BuildReleaseRefusedException.Reason.CONFIRM_MISMATCH, refused.reason());
        assertEquals(0, fixture.stores.rows.size());
    }

    @Test
    void theHistoryRouteReadsTheRollbacksOfTheRelease(@TempDir Path dir) throws IOException {
        Fixture fixture = new Fixture(dir);
        fixture.release("S");
        fixture.captured("S", "apps/replaced.txt");
        fixture.stores.rows.add(new BuildReleaseRollback(
                UUID.randomUUID(),
                TENANT,
                fixture.batch.id(),
                BuildReleaseRollbackStatus.RUNNING,
                1,
                0,
                0,
                "operator-1",
                NOW,
                null,
                null,
                null));

        ResponseEntity<PageResult<BuildReleaseRollbackController.RollbackView>> answer =
                fixture.controller().history(OPERATOR, fixture.batch.id().toString(), 1, 20);

        assertEquals(HttpStatus.OK, answer.getStatusCode());
        assertNotNull(answer.getBody());
        assertEquals(1, answer.getBody().total());
        assertEquals("RUNNING", answer.getBody().records().getFirst().status());
    }

    private static final class Fixture {
        private final BuildReleaseBatch batch;
        private final BuildRelease target;
        private final Stores stores = new Stores();
        private final Backups backups;
        private final Recorder audit = new Recorder();

        Fixture(Path dir) throws IOException {
            UUID batchId = UUID.randomUUID();
            UUID targetId = UUID.randomUUID();
            AgentId agent = AgentId.random();
            batch = new BuildReleaseBatch(
                    batchId,
                    TENANT,
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    BuildReleaseBatchStatus.SUCCEEDED,
                    1,
                    1,
                    0,
                    null,
                    null,
                    "operator-1",
                    NOW,
                    NOW,
                    1,
                    3L,
                    null,
                    null);
            target = new BuildRelease(
                    targetId,
                    batchId,
                    TENANT,
                    batch.configId(),
                    batch.runId(),
                    BuildReleaseStatus.SUCCEEDED,
                    agent,
                    "root",
                    "deploy",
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
            backups = new Backups(Files.writeString(dir.resolve("backup"), "old bytes"));
        }

        void release(String ignored) {
            stores.batches.add(batch);
            stores.targets.add(target);
        }

        void captured(String ignored, String path) {
            stores.files.add(new BuildReleaseFile(
                    UUID.randomUUID(),
                    TENANT,
                    batch.id(),
                    target.id(),
                    path,
                    BuildReleaseFileAction.REPLACED,
                    "a".repeat(64),
                    9L,
                    "backup",
                    BuildReleaseFileRollbackState.PENDING,
                    NOW,
                    null));
        }

        BuildReleaseRollbackController controller() {
            RollbackBuildReleaseUseCase useCase =
                    new RollbackBuildReleaseUseCase(stores, stores, stores, backups, new Configs(), audit, DIRECT);
            return new BuildReleaseRollbackController(useCase, null, Clock.systemUTC());
        }
    }

    private static final class Stores implements BuildReleaseStore, BuildReleaseFileStore, BuildReleaseRollbackStore {
        final List<BuildReleaseBatch> batches = new ArrayList<>();
        final List<BuildRelease> targets = new ArrayList<>();
        final List<BuildReleaseFile> files = new ArrayList<>();
        final List<BuildReleaseRollback> rows = new ArrayList<>();

        @Override
        public boolean createRunning(BuildReleaseBatch batch, List<BuildRelease> rows) {
            return true;
        }

        @Override
        public Optional<BuildReleaseBatch> findBatch(TenantId tenant, UUID batchId) {
            return batches.stream().filter(row -> row.id().equals(batchId)).findFirst();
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
            return batches;
        }

        @Override
        public List<BuildReleaseBatch> recentForConfig(TenantId tenant, UUID configId, int limit) {
            return batches;
        }

        @Override
        public List<BuildRelease> targets(TenantId tenant, UUID batchId) {
            return targets.stream().filter(row -> row.batchId().equals(batchId)).toList();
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

        @Override
        public void capture(BuildReleaseFile file) {
            files.add(file);
        }

        @Override
        public List<BuildReleaseFile> forBatch(TenantId tenant, UUID batchId) {
            return files.stream().filter(row -> row.batchId().equals(batchId)).toList();
        }

        @Override
        public List<BuildReleaseFile> forTarget(TenantId tenant, UUID batchId, UUID targetId) {
            return forBatch(tenant, batchId).stream()
                    .filter(row -> row.targetId().equals(targetId))
                    .toList();
        }

        @Override
        public List<BuildReleaseFile> forTenant(TenantId tenant) {
            return files;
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
            return 0;
        }

        private final Map<UUID, List<UUID>> selectedTargets = new HashMap<>();

        @Override
        public boolean createRunning(BuildReleaseRollback rollback, List<UUID> targetIds) {
            rows.add(rollback);
            selectedTargets.put(rollback.id(), List.copyOf(targetIds));
            return true;
        }

        @Override
        public List<UUID> targetIds(TenantId tenant, UUID rollbackId) {
            return selectedTargets.getOrDefault(rollbackId, List.of());
        }

        @Override
        public Optional<BuildReleaseRollback> find(TenantId tenant, UUID rollbackId) {
            return rows.stream().filter(row -> row.id().equals(rollbackId)).findFirst();
        }

        @Override
        public List<BuildReleaseRollback> recentForBatch(TenantId tenant, UUID batchId, int limit) {
            return rows.stream().filter(row -> row.batchId().equals(batchId)).toList();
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
        private final Path content;

        Backups(Path content) {
            this.content = content;
        }

        @Override
        public Path groundFor(UUID releaseId, UUID targetId, String relativePath) {
            return content;
        }

        @Override
        public String referenceFor(UUID releaseId, UUID targetId, String relativePath) {
            return content.toString();
        }

        @Override
        public Path resolve(String reference) {
            return content;
        }

        @Override
        public boolean hasRoomFor(long bytes) {
            return true;
        }

        @Override
        public void discardRelease(UUID releaseId) {}
    }

    private static final class Recorder implements AuditRecorder {
        final List<AuditEvent> events = new ArrayList<>();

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
    /** Answers any config id the fixture's batch names, so the BUILD_CONFIG row check has an owner. */
    private static final class Configs implements BuildConfigStore {

        @Override
        public List<BuildConfig> list(TenantId tenant) {
            return List.of();
        }

        @Override
        public Optional<BuildConfig> find(TenantId tenant, UUID id) {
            return Optional.of(new BuildConfig(
                    id,
                    tenant,
                    "release-app",
                    UUID.randomUUID(),
                    "main",
                    "./build.sh",
                    BuildType.SHELL,
                    null,
                    null,
                    List.of("dist/app.jar"),
                    7,
                    NOW,
                    "operator-1",
                    NOW,
                    "operator-1",
                    null,
                    false));
        }

        @Override
        public Optional<BuildConfig> findById(UUID id) {
            return find(TENANT, id);
        }

        @Override
        public Optional<BuildConfig> findByName(TenantId tenant, String name) {
            return Optional.empty();
        }

        @Override
        public List<BuildConfig> listByRepository(TenantId tenant, UUID repositoryId) {
            return List.of();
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
    }
}
