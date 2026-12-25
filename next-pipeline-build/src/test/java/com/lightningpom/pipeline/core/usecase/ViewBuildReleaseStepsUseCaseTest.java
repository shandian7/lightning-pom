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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.build.BuildReleaseBatch;
import com.lightningpom.core.build.BuildReleaseBatchStatus;
import com.lightningpom.core.build.BuildReleaseNotFoundException;
import com.lightningpom.core.build.BuildReleaseStatus;
import com.lightningpom.core.build.BuildReleaseStepKind;
import com.lightningpom.core.build.BuildReleaseStepStatus;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.pipeline.core.build.BuildRelease;
import com.lightningpom.pipeline.core.build.BuildReleaseStep;
import com.lightningpom.pipeline.core.build.BuildReleaseStepEntry;
import com.lightningpom.pipeline.core.build.BuildReleaseStepStore;
import com.lightningpom.pipeline.core.build.BuildReleaseStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The step log's scope and cursor: another address is the missing read, and the page is bounded. */
class ViewBuildReleaseStepsUseCaseTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Principal OPERATOR = new Principal("operator-1", TENANT, Set.of(Role.OPERATOR));
    private static final Principal OBSERVER = new Principal("observer-1", TENANT, Set.of(Role.OBSERVER));
    private static final Instant NOW = Instant.parse("2026-11-15T09:00:00Z");
    private static final UUID CONFIG = UUID.randomUUID();
    private static final UUID RUN = UUID.randomUUID();

    @Test
    void theLogCarriesEachTargetAndLeavesSharedPullsWithoutOne() {
        Fixture fixture = new Fixture();
        BuildRelease target = fixture.target("apps/widget");
        BuildReleaseStep pull = fixture.step(null, BuildReleaseStepKind.PULL, BuildReleaseStepStatus.SUCCEEDED);
        BuildReleaseStep push = fixture.step(target.id(), BuildReleaseStepKind.PUSH, BuildReleaseStepStatus.SUCCEEDED);
        fixture.steps.add(pull);
        fixture.steps.add(push);

        List<BuildReleaseStepEntry> entries =
                fixture.useCase.steps(OPERATOR, TENANT, CONFIG, RUN, fixture.batch.id(), null, 0, 200);

        assertEquals(2, entries.size());
        assertNull(entries.getFirst().target(), "a pull belongs to the batch");
        assertEquals("apps/widget", entries.get(1).target().targetPath());
        assertEquals(200, fixture.steps.lastLimit);
    }

    @Test
    void theCursorAndTheTargetFilterAreBothTheQueryNotTheReadersGuesses() {
        Fixture fixture = new Fixture();
        BuildRelease first = fixture.target("apps/one");
        BuildRelease second = fixture.target("apps/two");
        BuildReleaseStep one = fixture.step(first.id(), BuildReleaseStepKind.PUSH, BuildReleaseStepStatus.SUCCEEDED);
        BuildReleaseStep two = fixture.step(second.id(), BuildReleaseStepKind.PUSH, BuildReleaseStepStatus.SUCCEEDED);
        fixture.steps.add(one);
        fixture.steps.add(two);

        List<BuildReleaseStepEntry> onlySecond =
                fixture.useCase.steps(OPERATOR, TENANT, CONFIG, RUN, fixture.batch.id(), second.id(), 0, 200);
        assertEquals(
                List.of(two.sequence()),
                onlySecond.stream().map(entry -> entry.step().sequence()).toList());

        List<BuildReleaseStepEntry> afterFirst =
                fixture.useCase.steps(OPERATOR, TENANT, CONFIG, RUN, fixture.batch.id(), null, one.sequence(), 200);
        assertEquals(1, afterFirst.size());
        assertEquals(two.sequence(), afterFirst.getFirst().step().sequence());
    }

    @Test
    void theWindowIsRefusedBeyondTheCeilingAndANegativeCursorStartsAtTheBeginning() {
        Fixture fixture = new Fixture();
        fixture.steps.add(fixture.step(null, BuildReleaseStepKind.PULL, BuildReleaseStepStatus.SUCCEEDED));

        fixture.useCase.steps(OPERATOR, TENANT, CONFIG, RUN, fixture.batch.id(), null, -5, 0);
        assertEquals(200, fixture.steps.lastLimit, "zero means the default page");
        assertEquals(0, fixture.steps.lastAfter, "a negative cursor asks for the first page");

        fixture.useCase.steps(OPERATOR, TENANT, CONFIG, RUN, fixture.batch.id(), null, 0, 200);
        assertEquals(200, fixture.steps.lastLimit, "the ceiling is the page size every list read uses");

        assertThrows(
                IllegalArgumentException.class,
                () -> fixture.useCase.steps(OPERATOR, TENANT, CONFIG, RUN, fixture.batch.id(), null, 0, 10_000),
                "a capped answer to 'give me 5000' is the same lie as an unbounded one");
        assertEquals(200, fixture.steps.lastLimit, "the refused window read nothing");
    }

    @Test
    void anotherConfigurationRunBatchOrTargetIsTheMissingRead() {
        Fixture fixture = new Fixture();

        assertThrows(
                BuildReleaseNotFoundException.class,
                () -> fixture.useCase.steps(
                        OPERATOR, TENANT, UUID.randomUUID(), RUN, fixture.batch.id(), null, 0, 200));
        assertThrows(
                BuildReleaseNotFoundException.class,
                () -> fixture.useCase.steps(
                        OPERATOR, TENANT, CONFIG, UUID.randomUUID(), fixture.batch.id(), null, 0, 200));
        assertThrows(
                BuildReleaseNotFoundException.class,
                () -> fixture.useCase.steps(OPERATOR, TENANT, CONFIG, RUN, UUID.randomUUID(), null, 0, 200));
        assertThrows(
                BuildReleaseNotFoundException.class,
                () -> fixture.useCase.steps(
                        OPERATOR, TENANT, CONFIG, RUN, fixture.batch.id(), UUID.randomUUID(), 0, 200));
        assertThrows(
                AuthorizationException.class,
                () -> fixture.useCase.steps(OBSERVER, TENANT, CONFIG, RUN, fixture.batch.id(), null, 0, 200),
                "an observer reads the platform's own records, not the build domain's");
    }

    @Test
    void aStepAndItsTargetMustAgree() {
        Fixture fixture = new Fixture();
        BuildRelease target = fixture.target("apps/widget");
        BuildReleaseStep shared = fixture.step(null, BuildReleaseStepKind.PULL, BuildReleaseStepStatus.SUCCEEDED);
        BuildReleaseStep owned = fixture.step(target.id(), BuildReleaseStepKind.PUSH, BuildReleaseStepStatus.SUCCEEDED);

        assertThrows(IllegalArgumentException.class, () -> new BuildReleaseStepEntry(shared, target));
        assertThrows(IllegalArgumentException.class, () -> new BuildReleaseStepEntry(owned, null));
        assertThrows(IllegalArgumentException.class, () -> new BuildReleaseStepEntry(null, null));
        assertFalse(target.id().toString().isEmpty());
        assertTrue(shared.targetId() == null);
    }

    private static final class Fixture {

        final Steps steps = new Steps();
        final Releases releases = new Releases();
        final BuildReleaseBatch batch = new BuildReleaseBatch(
                UUID.randomUUID(),
                TENANT,
                CONFIG,
                RUN,
                BuildReleaseBatchStatus.RUNNING,
                2,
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
        final ViewBuildReleaseStepsUseCase useCase = new ViewBuildReleaseStepsUseCase(releases, steps);

        Fixture() {
            releases.batch = batch;
            target("apps/one");
            target("apps/two");
        }

        BuildRelease target(String path) {
            BuildRelease row = new BuildRelease(
                    UUID.randomUUID(),
                    batch.id(),
                    TENANT,
                    CONFIG,
                    RUN,
                    BuildReleaseStatus.RUNNING,
                    AgentId.random(),
                    "files",
                    path,
                    false,
                    null,
                    null,
                    "operator-1",
                    NOW,
                    null,
                    null,
                    0,
                    0,
                    null,
                    null);
            releases.targets.add(row);
            return row;
        }

        BuildReleaseStep step(UUID targetId, BuildReleaseStepKind kind, BuildReleaseStepStatus status) {
            return new BuildReleaseStep(
                    steps.nextSequence(), TENANT, batch.id(), targetId, kind, status, "detail", NOW);
        }
    }

    private static final class Steps implements BuildReleaseStepStore {

        private final List<BuildReleaseStep> rows = new ArrayList<>();
        private long sequence;
        private int lastLimit = -1;
        private long lastAfter = -1;

        void add(BuildReleaseStep step) {
            rows.add(step);
        }

        long nextSequence() {
            return ++sequence;
        }

        @Override
        public void append(
                TenantId tenant,
                UUID batchId,
                UUID targetId,
                BuildReleaseStepKind kind,
                BuildReleaseStepStatus status,
                String detail,
                Instant occurredAt) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<BuildReleaseStep> read(
                TenantId tenant, UUID batchId, UUID targetId, long afterSequence, int limit) {
            lastAfter = afterSequence;
            lastLimit = limit;
            return rows.stream()
                    .filter(row -> row.batchId().equals(batchId))
                    .filter(row -> targetId == null || targetId.equals(row.targetId()))
                    .filter(row -> row.sequence() > afterSequence)
                    .limit(limit)
                    .toList();
        }
    }

    private static final class Releases implements BuildReleaseStore {

        BuildReleaseBatch batch;
        final List<BuildRelease> targets = new ArrayList<>();

        @Override
        public boolean createRunning(BuildReleaseBatch batch, List<BuildRelease> targets) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<BuildReleaseBatch> findBatch(TenantId tenant, UUID batchId) {
            return Optional.ofNullable(batch)
                    .filter(row -> row.id().equals(batchId) && row.tenant().equals(tenant));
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
            return List.of();
        }

        @Override
        public List<BuildReleaseBatch> recentForConfig(TenantId tenant, UUID configId, int limit) {
            return List.of();
        }

        @Override
        public List<BuildRelease> targets(TenantId tenant, UUID batchId) {
            return targets.stream().filter(row -> row.batchId().equals(batchId)).toList();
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
