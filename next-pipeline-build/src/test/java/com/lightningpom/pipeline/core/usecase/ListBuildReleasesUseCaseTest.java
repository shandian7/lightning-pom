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
import com.lightningpom.core.build.BuildConfigNotFoundException;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseBatchStatus;
import com.lightningpom.core.build.BuildReleaseStatus;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.build.BuildRunNotFoundException;
import com.lightningpom.core.build.BuildRunStatus;
import com.lightningpom.core.build.BuildRunStore;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.pipeline.core.build.BuildConfig;
import com.lightningpom.pipeline.core.build.BuildConfigStore;
import com.lightningpom.pipeline.core.build.BuildRelease;
import com.lightningpom.pipeline.core.build.BuildReleaseSnapshot;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The history reads behind "retry the failed machines" and "roll back to the previous successful release". */
class ListBuildReleasesUseCaseTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Principal OPERATOR = new Principal("operator-1", TENANT, Set.of(Role.OPERATOR));
    private static final Instant NOW = Instant.parse("2026-11-15T09:00:00Z");
    private static final UUID CONFIG = UUID.randomUUID();
    private static final UUID RUN = UUID.randomUUID();
    private static final AgentId AGENT = AgentId.random();

    @Test
    void theRunHistoryAnswersSnapshotsWithTheirTargets() {
        Fixture fixture = new Fixture();
        fixture.releases.add(fixture.batch(NOW, 1), 1);

        List<BuildReleaseSnapshot> snapshots = fixture.useCase.listForRun(OPERATOR, TENANT, CONFIG, RUN, 20);

        assertEquals(1, snapshots.size());
        assertEquals(1, snapshots.getFirst().targets().size());
        assertEquals(20, fixture.releases.lastLimit);
    }

    @Test
    void anOverLargeWindowIsRefusedRatherThanCapped() {
        Fixture fixture = new Fixture();
        fixture.releases.add(fixture.batch(NOW, 1), 1);

        fixture.useCase.listForRun(OPERATOR, TENANT, CONFIG, RUN, 0);
        assertEquals(20, fixture.releases.lastLimit, "zero means the default");

        fixture.useCase.listForRun(OPERATOR, TENANT, CONFIG, RUN, 100);
        assertEquals(100, fixture.releases.lastLimit, "a window inside the ceiling is read as it was asked");

        assertThrows(
                IllegalArgumentException.class,
                () -> fixture.useCase.listForRun(OPERATOR, TENANT, CONFIG, RUN, 10_000),
                "a capped answer to 'give me 5000' is the same lie as an unbounded one");
        assertEquals(100, fixture.releases.lastLimit, "the refused window read nothing");
    }

    @Test
    void theConfigurationHistoryIsTheRollbackPicker() {
        Fixture fixture = new Fixture();
        fixture.releases.add(fixture.batch(NOW, 2), 2);

        List<BuildReleaseSnapshot> snapshots = fixture.useCase.listForConfig(OPERATOR, TENANT, CONFIG, 5);

        assertEquals(1, snapshots.size());
        assertEquals(2, snapshots.getFirst().targets().size());
        assertEquals(5, fixture.releases.lastLimit);
    }

    @Test
    void anUnknownConfigurationOrAnotherRunsOwnAddressIsTheMissingRead() {
        Fixture fixture = new Fixture();

        assertThrows(
                BuildConfigNotFoundException.class,
                () -> fixture.useCase.listForRun(OPERATOR, TENANT, UUID.randomUUID(), RUN, 20));
        assertThrows(
                BuildConfigNotFoundException.class,
                () -> fixture.useCase.listForConfig(OPERATOR, TENANT, UUID.randomUUID(), 20));
        assertThrows(
                BuildRunNotFoundException.class,
                () -> fixture.useCase.listForRun(OPERATOR, TENANT, CONFIG, UUID.randomUUID(), 20));

        BuildRun foreign = new BuildRun(
                UUID.randomUUID(),
                TENANT,
                UUID.randomUUID(),
                1,
                BuildRunStatus.SUCCEEDED,
                AGENT,
                "owner-1",
                NOW,
                NOW,
                NOW,
                null,
                null,
                false,
                null);
        fixture.runs.put(foreign);
        assertThrows(
                BuildRunNotFoundException.class,
                () -> fixture.useCase.listForRun(OPERATOR, TENANT, CONFIG, foreign.id(), 20));
    }

    @Test
    void aSnapshotCannotBeAssembledFromAMismatchedTargetList() {
        Fixture fixture = new Fixture();
        BuildReleaseBatch batch = fixture.batch(NOW, 1);

        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildReleaseSnapshot(batch, List.of()),
                "the batch says one target; an empty list is a different release");
    }

    @Test
    void aSnapshotWithNoRowsIsRefusedRatherThanGuessed() {
        Fixture fixture = new Fixture();
        assertThrows(IllegalArgumentException.class, () -> new BuildReleaseSnapshot(null, List.of()));
        assertTrue(fixture.releases.batches.isEmpty());
    }

    private static final class Fixture {

        final Configs configs = new Configs();
        final Runs runs = new Runs();
        final Releases releases = new Releases();
        final ListBuildReleasesUseCase useCase = new ListBuildReleasesUseCase(configs, runs, releases);

        Fixture() {
            runs.put(new BuildRun(
                    RUN,
                    TENANT,
                    CONFIG,
                    1,
                    BuildRunStatus.SUCCEEDED,
                    AGENT,
                    "owner-1",
                    NOW,
                    NOW,
                    NOW,
                    null,
                    null,
                    false,
                    null));
        }

        BuildReleaseBatch batch(Instant requestedAt, int targetCount) {
            return new BuildReleaseBatch(
                    UUID.randomUUID(),
                    TENANT,
                    CONFIG,
                    RUN,
                    BuildReleaseBatchStatus.SUCCEEDED,
                    targetCount,
                    targetCount,
                    0,
                    null,
                    null,
                    "operator-1",
                    requestedAt,
                    requestedAt.plusSeconds(1),
                    0,
                    0,
                    null,
                    null);
        }
    }

    private static final class Configs implements BuildConfigStore {

        @Override
        public List<BuildConfig> list(TenantId tenant) {
            return List.of();
        }

        @Override
        public Optional<BuildConfig> find(TenantId tenant, UUID id) {
            return CONFIG.equals(id)
                    ? Optional.of(new BuildConfig(
                            CONFIG,
                            TENANT,
                            "widget",
                            UUID.randomUUID(),
                            "main",
                            "mvn",
                            List.of("target/app.jar"),
                            14,
                            NOW,
                            "owner-1",
                            NOW,
                            "owner-1"))
                    : Optional.empty();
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
        public void create(BuildConfig config) {}

        @Override
        public boolean update(BuildConfig config, Instant expectedUpdatedAt) {
            return false;
        }

        @Override
        public boolean delete(TenantId tenant, UUID id) {
            return false;
        }
    }

    private static final class Runs implements BuildRunStore {

        final Map<UUID, BuildRun> rows = new LinkedHashMap<>();

        void put(BuildRun run) {
            rows.put(run.id(), run);
        }

        @Override
        public BuildRun createQueued(
                TenantId tenant, UUID id, UUID configId, AgentId runnerId, String requestedBy, Instant requestedAt) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<BuildRun> find(TenantId tenant, UUID id) {
            return Optional.ofNullable(rows.get(id)).filter(run -> run.tenant().equals(tenant));
        }

        @Override
        public List<BuildRun> recent(TenantId tenant, UUID configId, int limit) {
            return List.of();
        }

        @Override
        public Optional<String> findLastSucceededCommit(TenantId tenant, UUID configId) {
            return Optional.empty();
        }

        @Override
        public boolean markRunning(TenantId tenant, UUID id, Instant startedAt) {
            return false;
        }

        @Override
        public boolean finish(
                TenantId tenant,
                UUID id,
                BuildRunStatus status,
                Integer exitCode,
                String failureReason,
                String commitSha,
                String sourceRevision,
                boolean logTruncated,
                Instant finishedAt) {
            return false;
        }
    }

    private static final class Releases implements BuildReleaseStore {

        final List<BuildReleaseBatch> batches = new ArrayList<>();
        final Map<UUID, List<BuildRelease>> targets = new LinkedHashMap<>();
        int lastLimit;

        void add(BuildReleaseBatch batch, int targetCount) {
            batches.add(batch);
            List<BuildRelease> rows = new ArrayList<>(targetCount);
            for (int index = 0; index < targetCount; index++) {
                rows.add(new BuildRelease(
                        UUID.randomUUID(),
                        batch.id(),
                        TENANT,
                        batch.configId(),
                        batch.runId(),
                        BuildReleaseStatus.SUCCEEDED,
                        AgentId.random(),
                        "files",
                        "apps/" + index,
                        false,
                        null,
                        null,
                        "operator-1",
                        batch.requestedAt(),
                        batch.requestedAt(),
                        batch.finishedAt(),
                        1,
                        10,
                        null,
                        null));
            }
            targets.put(batch.id(), rows);
        }

        @Override
        public boolean createRunning(BuildReleaseBatch batch, List<BuildRelease> rows) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<BuildReleaseBatch> findBatch(TenantId tenant, UUID batchId) {
            return batches.stream()
                    .filter(row -> row.id().equals(batchId) && row.tenant().equals(tenant))
                    .findFirst();
        }

        @Override
        public Optional<BuildReleaseBatch> findRunningForRun(TenantId tenant, UUID runId) {
            return Optional.empty();
        }

        private final Set<UUID> cancelledBatches = new HashSet<>();

        @Override
        public boolean requestCancel(TenantId tenant, UUID batchId, Instant requestedAt) {
            BuildReleaseBatch found = findBatch(tenant, batchId).orElse(null);
            if (found == null || found.status().isTerminal()) {
                return false;
            }
            return cancelledBatches.add(batchId);
        }

        @Override
        public boolean cancelRequested(TenantId tenant, UUID batchId) {
            return findBatch(tenant, batchId).isPresent() && cancelledBatches.contains(batchId);
        }

        @Override
        public List<BuildReleaseBatch> recentForRun(TenantId tenant, UUID runId, int limit) {
            lastLimit = limit;
            return batches.stream()
                    .filter(row -> row.runId().equals(runId))
                    .limit(limit)
                    .toList();
        }

        @Override
        public List<BuildReleaseBatch> recentForConfig(TenantId tenant, UUID configId, int limit) {
            lastLimit = limit;
            return batches.stream()
                    .filter(row -> row.configId().equals(configId))
                    .limit(limit)
                    .toList();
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
            return false;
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
            return false;
        }
    }
}
