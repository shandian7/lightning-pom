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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.security.RowScopeDeniedException;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.build.BuildRelease;
import com.lightningpom.pipeline.core.build.BuildReleaseRefusedException;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** A cancel files an intent once, audits counts only, and never rewrites a finished batch. */
class CancelBuildReleaseUseCaseTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final TenantId OTHER = new TenantId(UUID.randomUUID());
    private static final Instant NOW = Instant.parse("2026-11-15T09:00:00Z");
    private static final Principal OPERATOR = new Principal("operator-1", TENANT, Set.of(Role.OPERATOR));
    private static final UnitOfWork DIRECT = new UnitOfWork() {
        @Override
        public <T> T run(Supplier<T> work) {
            return work.get();
        }
    };

    @Test
    void aRunningBatchIsFlaggedOnceAndTheChainHearsCountsOnly() {
        Fixture fixture = new Fixture();
        BuildReleaseBatch batch = fixture.batch(BuildReleaseBatchStatus.RUNNING, 3, 0, 0, null);
        fixture.target(batch, BuildReleaseStatus.SUCCEEDED, 1);
        fixture.target(batch, BuildReleaseStatus.RUNNING, 0);
        fixture.target(batch, BuildReleaseStatus.RUNNING, 0);

        var view = fixture.useCase.cancel(OPERATOR, TENANT, batch.id(), NOW);

        assertTrue(fixture.store.cancelRequested(TENANT, batch.id()));
        assertEquals(3, view.targets().size());
        assertEquals(1, fixture.audit.events.size());
        AuditEvent event = fixture.audit.events.getFirst();
        assertEquals("build.release.cancel", event.action());
        assertEquals("release/" + batch.id(), event.target());
        assertEquals("operator-1", event.actor());
        assertTrue(event.detail().contains("count=3"), event.detail());
        assertTrue(event.detail().contains("code=2"), event.detail());
        assertFalse(event.detail().contains("/"), "no path may reach the chain");
    }

    @Test
    void aSecondCancelDoesNotReachTheChain() {
        Fixture fixture = new Fixture();
        BuildReleaseBatch batch = fixture.batch(BuildReleaseBatchStatus.RUNNING, 2, 0, 0, null);
        fixture.target(batch, BuildReleaseStatus.RUNNING, 0);
        fixture.target(batch, BuildReleaseStatus.RUNNING, 0);

        fixture.useCase.cancel(OPERATOR, TENANT, batch.id(), NOW);
        fixture.useCase.cancel(OPERATOR, TENANT, batch.id(), NOW.plusSeconds(1));

        assertEquals(1, fixture.audit.events.size(), "only the first cancel is a real stop");
    }

    @Test
    void aFinishedOrMissingBatchRefusesWithoutTouchingTheChain() {
        Fixture fixture = new Fixture();
        BuildReleaseBatch done = fixture.batch(BuildReleaseBatchStatus.SUCCEEDED, 1, 1, 0, null);

        BuildReleaseRefusedException finished = assertThrows(
                BuildReleaseRefusedException.class, () -> fixture.useCase.cancel(OPERATOR, TENANT, done.id(), NOW));
        assertEquals(BuildReleaseRefusedException.Reason.ALREADY_FINISHED, finished.reason());
        assertThrows(
                BuildReleaseRefusedException.class,
                () -> fixture.useCase.cancel(OPERATOR, TENANT, UUID.randomUUID(), NOW));
        assertEquals(0, fixture.audit.events.size());
    }

    @Test
    void anotherTenantCannotFlagThisBatch() {
        Fixture fixture = new Fixture();
        BuildReleaseBatch batch = fixture.batch(BuildReleaseBatchStatus.RUNNING, 1, 0, 0, null);

        assertFalse(fixture.store.requestCancel(OTHER, batch.id(), NOW));
        assertFalse(fixture.store.cancelRequested(OTHER, batch.id()));
        assertTrue(fixture.store.cancelRequested(TENANT, batch.id()) == false);
    }

    /**
     * The action grant says the caller may cancel releases; it does not say which configurations. A custom role
     * limited to other configuration ids must be refused by the same BUILD_CONFIG row check the rollback and
     * build-run cancellation paths make.
     */
    @Test
    void aCallerOutsideTheConfigurationsRowScopeCannotCancel() {
        Fixture fixture = new Fixture();
        BuildReleaseBatch batch = fixture.batch(BuildReleaseBatchStatus.RUNNING, 1, 0, 0, null);

        Map<ResourceType, ResolvedScope> scopes = new EnumMap<>(ResourceType.class);
        for (ResourceType type : ResourceType.values()) {
            scopes.put(type, ResolvedScope.all());
        }
        scopes.put(ResourceType.BUILD_CONFIG, new ResolvedScope(false, false, Set.of(UUID.randomUUID())));
        PermissionContext.set(new PermissionSnapshot(
                RoleBasedAuthorizer.grantsOf(Role.OPERATOR), Set.of(), Set.of(), scopes, false, List.of()));
        try {
            assertThrows(
                    RowScopeDeniedException.class, () -> fixture.useCase.cancel(OPERATOR, TENANT, batch.id(), NOW));
            assertFalse(fixture.store.cancelRequested(TENANT, batch.id()), "a refused cancel must not flag the batch");
            assertEquals(0, fixture.audit.events.size());
        } finally {
            PermissionContext.clear();
        }
    }

    private static final class Fixture {
        private final Store store = new Store();
        private final Configs configs = new Configs();
        private final Recorder audit = new Recorder();
        private final CancelBuildReleaseUseCase useCase = new CancelBuildReleaseUseCase(store, configs, audit, DIRECT);

        private BuildReleaseBatch batch(
                BuildReleaseBatchStatus status, int targets, int succeeded, int failed, String reason) {
            UUID id = UUID.randomUUID();
            BuildReleaseBatch batch = new BuildReleaseBatch(
                    id,
                    TENANT,
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    status,
                    targets,
                    succeeded,
                    failed,
                    null,
                    null,
                    "operator-1",
                    NOW,
                    status.isTerminal() ? NOW : null,
                    status.isTerminal() ? succeeded : 0,
                    status.isTerminal() ? 100L * succeeded : 0L,
                    reason,
                    null);
            store.batches.put(id, batch);
            return batch;
        }

        private BuildRelease target(BuildReleaseBatch batch, BuildReleaseStatus status, int artifacts) {
            BuildRelease target = new BuildRelease(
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
                    artifacts,
                    100L * artifacts,
                    null,
                    null);
            store.targets.computeIfAbsent(batch.id(), key -> new ArrayList<>()).add(target);
            return target;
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
            return batches.values().stream()
                    .filter(row -> row.tenant().equals(tenant) && row.runId().equals(runId))
                    .findFirst();
        }

        @Override
        public boolean requestCancel(TenantId tenant, UUID batchId, Instant requestedAt) {
            BuildReleaseBatch found = batches.get(batchId);
            if (found == null
                    || !found.tenant().equals(tenant)
                    || found.status().isTerminal()) {
                return false;
            }
            return cancelled.add(batchId);
        }

        @Override
        public boolean cancelRequested(TenantId tenant, UUID batchId) {
            BuildReleaseBatch found = batches.get(batchId);
            return found != null && found.tenant().equals(tenant) && cancelled.contains(batchId);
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
            return targets.values().stream()
                    .flatMap(List::stream)
                    .filter(row -> row.id().equals(targetId))
                    .findFirst();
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
