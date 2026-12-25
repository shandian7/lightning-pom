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
import com.lightningpom.core.build.BuildReleaseStatus;
import com.lightningpom.core.build.BuildType;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.build.BuildRelease;
import com.lightningpom.pipeline.core.build.BuildReleaseRefusedException;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import com.lightningpom.pipeline.core.usecase.CancelBuildReleaseUseCase;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/** The flat cancel door answers 202 with the batch as it stands, and refuses a finished one. */
class BuildReleaseCancelControllerTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant NOW = Instant.parse("2026-11-15T09:00:00Z");
    private static final Principal OPERATOR = new Principal("operator-1", TENANT, Set.of(Role.OPERATOR));

    @Test
    void aRunningBatchIsFlaggedAndAnsweredWithItsTargets() {
        Fixture fixture = new Fixture();
        BuildReleaseBatch batch = fixture.batch(BuildReleaseBatchStatus.RUNNING);
        fixture.target(batch);

        BuildReleaseCancelController controller = new BuildReleaseCancelController(
                new CancelBuildReleaseUseCase(fixture.store, fixture.configs, fixture.audit, DIRECT),
                Clock.systemUTC());
        ResponseEntity<ReleaseView> answer =
                controller.cancel(OPERATOR, batch.id().toString());

        assertEquals(HttpStatus.ACCEPTED, answer.getStatusCode());
        ReleaseView view = answer.getBody();
        assertNotNull(view);
        assertEquals(batch.id(), view.id());
        assertEquals(1, view.targets().size());
        assertEquals("RUNNING", view.status(), "the flag is an intent; only the driver writes a terminal");
        assertEquals(1, fixture.audit.events.size());
        assertEquals("build.release.cancel", fixture.audit.events.getFirst().action());
    }

    @Test
    void aFinishedBatchIsRefusedRatherThanSilentlyFlagged() {
        Fixture fixture = new Fixture();
        BuildReleaseBatch batch = fixture.batch(BuildReleaseBatchStatus.SUCCEEDED);
        fixture.target(batch);
        BuildReleaseCancelController controller = new BuildReleaseCancelController(
                new CancelBuildReleaseUseCase(fixture.store, fixture.configs, fixture.audit, DIRECT),
                Clock.systemUTC());

        BuildReleaseRefusedException refused = assertThrows(
                BuildReleaseRefusedException.class,
                () -> controller.cancel(OPERATOR, batch.id().toString()));
        assertEquals(BuildReleaseRefusedException.Reason.ALREADY_FINISHED, refused.reason());
        assertEquals(0, fixture.audit.events.size());
    }

    private static final UnitOfWork DIRECT = new UnitOfWork() {
        @Override
        public <T> T run(Supplier<T> work) {
            return work.get();
        }
    };

    private static final class Fixture {
        private final Store store = new Store();
        private final Configs configs = new Configs();
        private final Recorder audit = new Recorder();

        private BuildReleaseBatch batch(BuildReleaseBatchStatus status) {
            UUID id = UUID.randomUUID();
            boolean terminal = status.isTerminal();
            BuildReleaseBatch batch = new BuildReleaseBatch(
                    id,
                    TENANT,
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    status,
                    1,
                    terminal && status == BuildReleaseBatchStatus.SUCCEEDED ? 1 : 0,
                    terminal && status == BuildReleaseBatchStatus.FAILED ? 1 : 0,
                    null,
                    null,
                    "operator-1",
                    NOW,
                    terminal ? NOW : null,
                    0,
                    0L,
                    terminal && status == BuildReleaseBatchStatus.FAILED ? "TARGETS_FAILED" : null,
                    null);
            store.batches.put(id, batch);
            return batch;
        }

        private void target(BuildReleaseBatch batch) {
            BuildReleaseStatus status = batch.status().isTerminal()
                    ? (batch.status() == BuildReleaseBatchStatus.SUCCEEDED
                            ? BuildReleaseStatus.SUCCEEDED
                            : BuildReleaseStatus.FAILED)
                    : BuildReleaseStatus.RUNNING;
            BuildRelease row = new BuildRelease(
                    UUID.randomUUID(),
                    batch.id(),
                    TENANT,
                    batch.configId(),
                    batch.runId(),
                    status,
                    AgentId.random(),
                    "root",
                    "deploy",
                    false,
                    null,
                    null,
                    "operator-1",
                    NOW,
                    NOW,
                    status.isTerminal() ? NOW : null,
                    0,
                    0L,
                    null,
                    null);
            store.targets.put(batch.id(), List.of(row));
        }
    }

    private static final class Configs implements BuildConfigStore {

        @Override
        public Optional<BuildConfig> find(TenantId tenant, UUID id) {
            return Optional.of(config(tenant, id));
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

        private static BuildConfig config(TenantId tenant, UUID id) {
            return new BuildConfig(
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
                    false);
        }
    }

    private static final class Store implements BuildReleaseStore {
        private final Map<UUID, BuildReleaseBatch> batches = new LinkedHashMap<>();
        private final Map<UUID, List<BuildRelease>> targets = new LinkedHashMap<>();
        private final Set<UUID> cancelled = new HashSet<>();

        @Override
        public boolean createRunning(BuildReleaseBatch batch, List<BuildRelease> rows) {
            batches.put(batch.id(), batch);
            targets.put(batch.id(), List.copyOf(rows));
            return true;
        }

        @Override
        public Optional<BuildReleaseBatch> findBatch(TenantId tenant, UUID batchId) {
            return Optional.ofNullable(batches.get(batchId))
                    .filter(row -> row.tenant().equals(tenant));
        }

        @Override
        public Optional<BuildReleaseBatch> findRunningForRun(TenantId tenant, UUID runId) {
            return Optional.empty();
        }

        @Override
        public boolean requestCancel(TenantId tenant, UUID batchId, Instant requestedAt) {
            BuildReleaseBatch found = batches.get(batchId);
            return found != null && !found.status().isTerminal() && cancelled.add(batchId);
        }

        @Override
        public boolean cancelRequested(TenantId tenant, UUID batchId) {
            return cancelled.contains(batchId);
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
        public PageResult<BuildReleaseBatch> pageRecentForRun(TenantId tenant, UUID runId, PageRequest request) {
            return PageResult.of(List.of(), 0, request);
        }

        @Override
        public PageResult<BuildReleaseBatch> pageRecentForConfig(TenantId tenant, UUID configId, PageRequest request) {
            return PageResult.of(List.of(), 0, request);
        }

        @Override
        public List<BuildRelease> targets(TenantId tenant, UUID batchId) {
            return targets.getOrDefault(batchId, List.of());
        }

        @Override
        public Optional<BuildRelease> findTarget(TenantId tenant, UUID targetId) {
            return Optional.empty();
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
}
