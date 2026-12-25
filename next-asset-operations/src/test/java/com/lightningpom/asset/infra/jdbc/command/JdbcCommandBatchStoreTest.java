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
package com.lightningpom.asset.infra.jdbc.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.core.command.CommandBatch;
import com.lightningpom.asset.core.command.CommandBatchStaleRun;
import com.lightningpom.asset.core.command.CommandBatchTarget;
import com.lightningpom.asset.core.command.CommandRun;
import com.lightningpom.asset.core.command.CommandRunStore;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.command.CommandRunStatus;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.lightningpom.platform.infra.jdbc.tx.SpringUnitOfWork;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class JdbcCommandBatchStoreTest {

    @TempDir
    Path dir;

    private JdbcTemplate jdbc;
    private JdbcCommandBatchStore batches;
    private CommandRunStore runs;
    private final TenantId tenant = TenantId.STANDALONE;
    private final Instant now = Instant.parse("2026-11-20T00:00:00Z");

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource =
                new DriverManagerDataSource("jdbc:sqlite:" + dir.resolve("batch-store.db"));
        new FlywayMigrator(dataSource);
        jdbc = new JdbcTemplate(dataSource);
        batches = new JdbcCommandBatchStore(jdbc);
        runs = new JdbcCommandRunStore(jdbc);
    }

    private CommandBatch newBatch(UUID id, int targets) {
        return CommandBatch.unleased(
                id, tenant, UUID.randomUUID(), "actor", targets, 2, 60_000L, now, Map.of("K", "v"), Map.of());
    }

    private CommandRun queuedRun(UUID id, AgentId agent, Instant createdAt) {
        return new CommandRun(
                id,
                tenant,
                agent,
                "actor",
                UUID.randomUUID().toString(),
                null,
                CommandRunStatus.QUEUED,
                null,
                null,
                null,
                0,
                null,
                0,
                false,
                false,
                createdAt,
                null,
                null);
    }

    @Test
    void createFindAndTargetsRoundTrip() {
        UUID id = UUID.randomUUID();
        AgentId a = new AgentId(UUID.randomUUID());
        AgentId b = new AgentId(UUID.randomUUID());
        batches.create(
                newBatch(id, 2),
                List.of(CommandBatchTarget.pending(id, a, now), CommandBatchTarget.pending(id, b, now)));

        CommandBatch found = batches.find(tenant, id).orElseThrow();
        assertEquals(2, found.targetCount());
        assertEquals(Map.of("K", "v"), found.variables());
        assertFalse(found.cancelRequested());
        assertNull(found.dispatchOwner());
        assertEquals(2, batches.targets(id).size());
        assertTrue(batches.find(tenant, UUID.randomUUID()).isEmpty());
    }

    @Test
    void linkAndFailTargetAreVisibleInTheTargetRow() {
        UUID id = UUID.randomUUID();
        AgentId a = new AgentId(UUID.randomUUID());
        batches.create(newBatch(id, 1), List.of(CommandBatchTarget.pending(id, a, now)));
        UUID runId = UUID.randomUUID();
        batches.linkTarget(id, a, runId);
        assertEquals(runId, batches.targets(id).getFirst().runId());

        UUID id2 = UUID.randomUUID();
        AgentId b = new AgentId(UUID.randomUUID());
        batches.create(newBatch(id2, 1), List.of(CommandBatchTarget.pending(id2, b, now)));
        batches.failTarget(id2, b, "x".repeat(400));
        assertEquals(256, batches.targets(id2).getFirst().error().length());
    }

    @Test
    void cancelFlipsOnceAndIsTenantScoped() {
        UUID id = UUID.randomUUID();
        AgentId a = new AgentId(UUID.randomUUID());
        batches.create(newBatch(id, 1), List.of(CommandBatchTarget.pending(id, a, now)));
        assertFalse(batches.find(tenant, id).orElseThrow().cancelRequested());
        assertTrue(batches.requestCancel(tenant, id));
        assertTrue(batches.find(tenant, id).orElseThrow().cancelRequested());
        assertFalse(batches.requestCancel(tenant, id));
        assertFalse(batches.requestCancel(TenantId.parse(UUID.randomUUID().toString()), id));
    }

    @Test
    void claimDueSkipsLeasedAndCancelledAndFullyDispatchedBatches() {
        UUID free = UUID.randomUUID();
        UUID leased = UUID.randomUUID();
        UUID cancelled = UUID.randomUUID();
        UUID done = UUID.randomUUID();
        AgentId a = new AgentId(UUID.randomUUID());
        for (UUID id : List.of(free, leased, cancelled, done)) {
            batches.create(newBatch(id, 1), List.of(CommandBatchTarget.pending(id, a, now)));
        }
        assertTrue(batches.claim(leased, "other", now.plusSeconds(60)));
        batches.requestCancel(tenant, cancelled);
        batches.linkTarget(done, a, UUID.randomUUID());

        List<CommandBatch> due = batches.claimDue(now, 16);
        assertEquals(List.of(free), due.stream().map(CommandBatch::id).toList());
        // A held lease is not claimable by a second owner until it expires.
        assertFalse(batches.claim(leased, "me", now.plusSeconds(60)));
        assertTrue(batches.claim(leased, "me", now.plusSeconds(61)));
    }

    @Test
    void activeCountAndPendingTargetsTrackTheQueue() {
        UUID id = UUID.randomUUID();
        AgentId a = new AgentId(UUID.randomUUID());
        AgentId b = new AgentId(UUID.randomUUID());
        batches.create(
                newBatch(id, 2),
                List.of(CommandBatchTarget.pending(id, a, now), CommandBatchTarget.pending(id, b, now)));
        assertEquals(2, batches.pendingTargets(id, 10).size());
        assertEquals(0, batches.activeCount(id));

        UUID runId = UUID.randomUUID();
        runs.create(queuedRun(runId, a, now));
        batches.linkTarget(id, a, runId);
        assertEquals(1, batches.activeCount(id));
        assertEquals(List.of(b), batches.pendingTargets(id, 10));
    }

    @Test
    void sweepDeletesOldBatchesAndTheirTargets() {
        UUID old = UUID.randomUUID();
        UUID fresh = UUID.randomUUID();
        AgentId a = new AgentId(UUID.randomUUID());
        batches.create(
                CommandBatch.unleased(
                        old,
                        tenant,
                        UUID.randomUUID(),
                        "actor",
                        1,
                        2,
                        60_000L,
                        now.minusSeconds(86_400),
                        Map.of(),
                        Map.of()),
                List.of(CommandBatchTarget.pending(old, a, now.minusSeconds(86_400))));
        batches.create(newBatch(fresh, 1), List.of(CommandBatchTarget.pending(fresh, a, now)));

        int removed = batches.sweep(tenant, now.minusSeconds(3600));
        assertEquals(1, removed);
        assertTrue(batches.find(tenant, old).isEmpty());
        assertTrue(batches.targets(old).isEmpty());
        assertTrue(batches.find(tenant, fresh).isPresent());
    }

    @Test
    void staleQueuedFindsLinkedRunsThatNeverStarted() {
        UUID id = UUID.randomUUID();
        AgentId a = new AgentId(UUID.randomUUID());
        batches.create(newBatch(id, 1), List.of(CommandBatchTarget.pending(id, a, now)));
        UUID runId = UUID.randomUUID();
        runs.create(queuedRun(runId, a, now.minusSeconds(120)));
        batches.linkTarget(id, a, runId);

        List<CommandBatchStaleRun> stale = batches.staleQueued(now.minusSeconds(60));
        assertEquals(1, stale.size());
        assertEquals(tenant, stale.getFirst().tenant());
        assertEquals(runId, stale.getFirst().runId());
        // A run created inside the window is not stale.
        assertTrue(batches.staleQueued(now.minusSeconds(180)).isEmpty());
    }

    @Test
    void pageReportsExactTotalAndOrder() {
        AgentId a = new AgentId(UUID.randomUUID());
        for (int i = 0; i < 3; i++) {
            UUID id = UUID.randomUUID();
            batches.create(
                    CommandBatch.unleased(
                            id,
                            tenant,
                            UUID.randomUUID(),
                            "actor",
                            1,
                            2,
                            60_000L,
                            now.plusSeconds(i),
                            Map.of(),
                            Map.of()),
                    List.of(CommandBatchTarget.pending(id, a, now)));
        }
        var page = batches.page(tenant, ResolvedScope.all(), "actor", PageRequest.of(1, 2));
        assertEquals(3, page.total());
        assertEquals(2, page.records().size());
        assertEquals(2, page.pages());
    }

    /**
     * The atomicity the dispatch fix relies on: the run row and the target link commit together. A link that
     * fails inside the unit of work rolls the run row back, so no orphan run exists and the target stays
     * pending for a clean retry — the exact window a separate write-after-create used to leave open.
     */
    @Test
    void aFailedLinkRollsBackTheRunRowAndLeavesTheTargetPending() {
        DataSourceTransactionManager txManager = new DataSourceTransactionManager(jdbc.getDataSource());
        SpringUnitOfWork unitOfWork = new SpringUnitOfWork(txManager);
        UUID id = UUID.randomUUID();
        AgentId a = new AgentId(UUID.randomUUID());
        batches.create(newBatch(id, 1), List.of(CommandBatchTarget.pending(id, a, now)));
        UUID runId = UUID.randomUUID();

        assertThrows(
                RuntimeException.class,
                () -> unitOfWork.run(() -> {
                    runs.create(queuedRun(runId, a, now));
                    batches.linkTarget(id, a, runId);
                    throw new IllegalStateException("link refused");
                }));

        assertTrue(runs.find(tenant, runId).isEmpty());
        assertNull(batches.targets(id).getFirst().runId());
        assertEquals(1, batches.pendingTargets(id, 10).size());
    }
}
