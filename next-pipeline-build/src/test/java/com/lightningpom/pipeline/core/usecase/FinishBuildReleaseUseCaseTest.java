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
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.pipeline.core.build.BuildRelease;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** The terminal writes of a target and a batch, and the chain event each one leaves. */
class FinishBuildReleaseUseCaseTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant NOW = Instant.parse("2026-11-15T09:00:00Z");
    private static final UUID CONFIG = UUID.randomUUID();
    private static final UUID RUN = UUID.randomUUID();
    private static final AgentId AGENT = AgentId.random();
    private static final UnitOfWork DIRECT = new UnitOfWork() {
        @Override
        public <T> T run(Supplier<T> work) {
            return work.get();
        }
    };

    @Test
    void aTargetEndsWithItsCountsAndTheChainHearsIt() {
        Fixture fixture = new Fixture();
        BuildRelease target = fixture.target();

        assertTrue(fixture.useCase.finishTarget(
                TENANT, target.id(), BuildReleaseStatus.SUCCEEDED, 2, 100L, null, null, NOW.plusSeconds(5)));

        BuildRelease finished = fixture.store.targets.get(target.id());
        assertEquals(BuildReleaseStatus.SUCCEEDED, finished.status());
        assertEquals(2, finished.artifactCount());
        assertEquals(100L, finished.artifactBytes());
        assertEquals(1, fixture.audit.events.size());
        assertEquals("build.release.finish", fixture.audit.events.getFirst().action());
        assertEquals("release/" + target.id(), fixture.audit.events.getFirst().target());
    }

    @Test
    void aPartialBatchEndsWithBothCountsAndNoReason() {
        Fixture fixture = new Fixture();
        BuildReleaseBatch batch = fixture.batch(2);

        assertTrue(fixture.useCase.finishBatch(
                TENANT, batch.id(), BuildReleaseBatchStatus.PARTIAL, 1, 1, 2, 80L, null, null, NOW.plusSeconds(5)));

        BuildReleaseBatch finished = fixture.store.batches.get(batch.id());
        assertEquals(BuildReleaseBatchStatus.PARTIAL, finished.status());
        assertEquals(1, finished.succeededCount());
        assertEquals(1, finished.failedCount());
        assertEquals(2, finished.artifactCount());
        assertEquals(1, fixture.audit.events.size());
        assertEquals("release/" + batch.id(), fixture.audit.events.getFirst().target());
        assertTrue(fixture.audit.events.getFirst().detail().contains("count=1"));
    }

    @Test
    void theFirstTerminalWinsAndALateSecondWriteLeavesNoSecondEvent() {
        Fixture fixture = new Fixture();
        BuildRelease target = fixture.target();
        assertTrue(fixture.useCase.finishTarget(
                TENANT, target.id(), BuildReleaseStatus.SUCCEEDED, 0, 0L, null, null, NOW.plusSeconds(5)));

        assertFalse(fixture.useCase.finishTarget(
                TENANT, target.id(), BuildReleaseStatus.FAILED, 0, 0L, "PUSH_FAILED", "late", NOW.plusSeconds(6)));
        assertEquals(1, fixture.audit.events.size());

        BuildReleaseBatch batch = fixture.batch(1);
        assertTrue(fixture.useCase.finishBatch(
                TENANT, batch.id(), BuildReleaseBatchStatus.SUCCEEDED, 1, 0, 0, 0L, null, null, NOW.plusSeconds(5)));
        assertFalse(fixture.useCase.finishBatch(
                TENANT,
                batch.id(),
                BuildReleaseBatchStatus.FAILED,
                0,
                1,
                0,
                0L,
                "TARGETS_FAILED",
                "late",
                NOW.plusSeconds(6)));
        assertEquals(2, fixture.audit.events.size());
    }

    @Test
    void anUnknownOrAnotherTenantsRowIsNotAWrite() {
        Fixture fixture = new Fixture();
        BuildRelease target = fixture.target();
        BuildReleaseBatch batch = fixture.batch(1);
        TenantId other = new TenantId(UUID.randomUUID());

        assertFalse(fixture.useCase.finishTarget(
                TENANT, UUID.randomUUID(), BuildReleaseStatus.SUCCEEDED, 0, 0L, null, null, NOW));
        assertFalse(
                fixture.useCase.finishTarget(other, target.id(), BuildReleaseStatus.SUCCEEDED, 0, 0L, null, null, NOW));
        assertFalse(fixture.useCase.finishBatch(
                TENANT, UUID.randomUUID(), BuildReleaseBatchStatus.SUCCEEDED, 1, 0, 0, 0L, null, null, NOW));
        assertFalse(fixture.useCase.finishBatch(
                other, batch.id(), BuildReleaseBatchStatus.SUCCEEDED, 1, 0, 0, 0L, null, null, NOW));
        assertTrue(fixture.audit.events.isEmpty());
    }

    @Test
    void aNonTerminalStatusOrANegativeDeliveryIsRefusedBeforeTheStore() {
        Fixture fixture = new Fixture();
        BuildRelease target = fixture.target();
        BuildReleaseBatch batch = fixture.batch(1);

        assertThrows(
                IllegalArgumentException.class,
                () -> fixture.useCase.finishTarget(
                        TENANT, target.id(), BuildReleaseStatus.RUNNING, 0, 0L, null, null, NOW));
        assertThrows(
                IllegalArgumentException.class,
                () -> fixture.useCase.finishTarget(
                        TENANT, target.id(), BuildReleaseStatus.SUCCEEDED, -1, 0L, null, null, NOW));
        assertThrows(
                IllegalArgumentException.class,
                () -> fixture.useCase.finishTarget(
                        TENANT, target.id(), BuildReleaseStatus.SUCCEEDED, 0, -1L, null, null, NOW));
        assertThrows(
                IllegalArgumentException.class,
                () -> fixture.useCase.finishBatch(
                        TENANT, batch.id(), BuildReleaseBatchStatus.RUNNING, 0, 0, 0, 0L, null, null, NOW));
        assertThrows(
                IllegalArgumentException.class,
                () -> fixture.useCase.finishBatch(
                        TENANT, batch.id(), BuildReleaseBatchStatus.FAILED, 0, 1, 0, 0L, null, null, NOW),
                "a failed batch names its reason");
        assertTrue(fixture.audit.events.isEmpty());
    }

    @Test
    void aRolledBackEventIsCountedAsAGapAndTheTerminalStillStands() {
        Fixture fixture = new Fixture();
        fixture.audit.fail = true;
        BuildRelease target = fixture.target();

        assertTrue(fixture.useCase.finishTarget(
                TENANT, target.id(), BuildReleaseStatus.SUCCEEDED, 0, 0L, null, null, NOW.plusSeconds(5)));

        assertEquals(1, fixture.gaps.count());
        assertEquals(
                BuildReleaseStatus.SUCCEEDED,
                fixture.store.targets.get(target.id()).status());
    }

    private static final class Fixture {

        final Store store = new Store();
        final Audit audit = new Audit();
        final AuditGapCounter gaps = new AuditGapCounter();
        final FinishBuildReleaseUseCase useCase = new FinishBuildReleaseUseCase(store, audit, DIRECT, gaps);

        BuildRelease target() {
            BuildRelease target = new BuildRelease(
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    TENANT,
                    CONFIG,
                    RUN,
                    BuildReleaseStatus.RUNNING,
                    AGENT,
                    "files",
                    "apps/widget",
                    false,
                    null,
                    null,
                    "operator-1",
                    NOW,
                    NOW,
                    null,
                    0,
                    0,
                    null,
                    null);
            store.targets.put(target.id(), target);
            return target;
        }

        BuildReleaseBatch batch(int targetCount) {
            BuildReleaseBatch batch = new BuildReleaseBatch(
                    UUID.randomUUID(),
                    TENANT,
                    CONFIG,
                    RUN,
                    BuildReleaseBatchStatus.RUNNING,
                    targetCount,
                    0,
                    0,
                    null,
                    null,
                    "operator-1",
                    NOW,
                    null,
                    0,
                    0,
                    null,
                    null);
            store.batches.put(batch.id(), batch);
            return batch;
        }
    }

    private static final class Store implements BuildReleaseStore {

        final Map<UUID, BuildRelease> targets = new LinkedHashMap<>();
        final Map<UUID, BuildReleaseBatch> batches = new LinkedHashMap<>();

        @Override
        public boolean createRunning(BuildReleaseBatch batch, List<BuildRelease> rows) {
            throw new UnsupportedOperationException();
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

        private final Set<UUID> cancelledBatches = new HashSet<>();

        @Override
        public boolean requestCancel(TenantId tenant, UUID batchId, Instant requestedAt) {
            BuildReleaseBatch found = batches.get(batchId);
            if (found == null
                    || !found.tenant().equals(tenant)
                    || found.status().isTerminal()) {
                return false;
            }
            return cancelledBatches.add(batchId);
        }

        @Override
        public boolean cancelRequested(TenantId tenant, UUID batchId) {
            BuildReleaseBatch found = batches.get(batchId);
            return found != null && found.tenant().equals(tenant) && cancelledBatches.contains(batchId);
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
            return targets.values().stream()
                    .filter(row -> row.tenant().equals(tenant) && row.batchId().equals(batchId))
                    .toList();
        }

        @Override
        public Optional<BuildRelease> findTarget(TenantId tenant, UUID targetId) {
            return Optional.ofNullable(targets.get(targetId))
                    .filter(row -> row.tenant().equals(tenant));
        }

        @Override
        public boolean startTarget(TenantId tenant, UUID targetId, Instant startedAt) {
            return false;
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
            BuildRelease row = targets.get(targetId);
            if (row == null || !row.tenant().equals(tenant) || row.status() != BuildReleaseStatus.RUNNING) {
                return false;
            }
            targets.put(
                    targetId,
                    new BuildRelease(
                            row.id(),
                            row.batchId(),
                            row.tenant(),
                            row.configId(),
                            row.runId(),
                            status,
                            row.targetAgentId(),
                            row.rootId(),
                            row.targetPath(),
                            row.replaceExisting(),
                            row.preScriptId(),
                            row.postScriptId(),
                            row.requestedBy(),
                            row.requestedAt(),
                            row.startedAt(),
                            finishedAt,
                            artifactCount,
                            artifactBytes,
                            failureReason,
                            failureDetail));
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
            BuildReleaseBatch row = batches.get(batchId);
            if (row == null || !row.tenant().equals(tenant) || row.status() != BuildReleaseBatchStatus.RUNNING) {
                return false;
            }
            batches.put(
                    batchId,
                    new BuildReleaseBatch(
                            row.id(),
                            row.tenant(),
                            row.configId(),
                            row.runId(),
                            status,
                            row.targetCount(),
                            succeededCount,
                            failedCount,
                            row.preScriptId(),
                            row.postScriptId(),
                            row.requestedBy(),
                            row.requestedAt(),
                            finishedAt,
                            artifactCount,
                            artifactBytes,
                            failureReason,
                            failureDetail));
            return true;
        }
    }

    private static final class Audit implements AuditRecorder {

        final List<AuditEvent> events = new ArrayList<>();
        final Set<String> actions = new LinkedHashSet<>();
        boolean fail;

        @Override
        public void append(AuditEvent event) {
            if (fail) {
                throw new IllegalStateException("the chain is unavailable");
            }
            events.add(event);
            actions.add(event.action());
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
