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
package com.lightningpom.pipeline.infra.jdbc.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.pipeline.PipelineConflictException;
import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.pipeline.core.pipeline.PipelineAdmissionStore;
import com.lightningpom.pipeline.core.pipeline.PipelineApproval;
import com.lightningpom.pipeline.core.pipeline.PipelineApprovalStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineApprovalVote;
import com.lightningpom.pipeline.core.pipeline.PipelineCancelResult;
import com.lightningpom.pipeline.core.pipeline.PipelineChainEvent;
import com.lightningpom.pipeline.core.pipeline.PipelineChainStore;
import com.lightningpom.pipeline.core.pipeline.PipelineChainTrigger;
import com.lightningpom.pipeline.core.pipeline.PipelineConcurrencyPolicy;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionRevision;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineJson;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueItem;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueState;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunExecution;
import com.lightningpom.pipeline.core.pipeline.PipelineRunIf;
import com.lightningpom.pipeline.core.pipeline.PipelineStageConfig;
import com.lightningpom.pipeline.core.pipeline.PipelineStageDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineStageOrchestration;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRetryRequest;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.pipeline.core.pipeline.PipelineTargetKind;
import com.lightningpom.pipeline.core.pipeline.PipelineTemplate;
import com.lightningpom.pipeline.core.pipeline.PipelineTrigger;
import com.lightningpom.pipeline.core.pipeline.PipelineTriggerKind;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.SQLException;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 真实 MySQL 上的行锁、活跃槽位、fencing 与恢复 ACK 证明。 */
@EnabledIfSystemProperty(named = "lightningpom.test.mysql.url", matches = ".+")
class MysqlPipelineStoreTest {

    private static final Instant AT = Instant.parse("2026-11-25T10:00:00Z");
    private static HikariDataSource dataSource;
    private static JdbcTemplate jdbc;
    private static PlatformTransactionManager transactions;

    @BeforeAll
    static void connectAndMigrate() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(System.getProperty("lightningpom.test.mysql.url"));
        config.setUsername(System.getProperty("lightningpom.test.mysql.username", "root"));
        config.setPassword(System.getProperty("lightningpom.test.mysql.password", ""));
        config.setMaximumPoolSize(8);
        dataSource = new HikariDataSource(config);
        new FlywayMigrator(dataSource);
        jdbc = new JdbcTemplate(dataSource);
        transactions = new DataSourceTransactionManager(dataSource);
    }

    @AfterAll
    static void close() {
        if (dataSource != null) {
            dataSource.close();
        }
    }

    @Test
    void admissionQueueClaimAndAdmissionUseTokenCasOnMysql() {
        PipelineAdmissionStore admission = new JdbcPipelineAdmissionStore(jdbc, DatabaseVendor.MYSQL);
        UUID tenant = UUID.randomUUID();
        UUID subject = UUID.randomUUID();
        PipelineQueueItem item = new PipelineQueueItem(
                UUID.randomUUID(),
                tenant,
                PipelineQueueItem.SubjectType.RUN,
                subject,
                subject,
                null,
                "definition:" + subject,
                5,
                PipelineQueueItem.State.WAITING,
                AT,
                AT.plusSeconds(3600),
                null,
                null,
                AT,
                AT);
        admission.createQueueItem(item);

        assertFalse(admission.admitQueueItem(tenant, item.id(), "wrong", AT));
        assertTrue(admission.claimQueueItem(tenant, item.id(), "claim", AT.plusSeconds(30), AT));
        assertFalse(admission.claimQueueItem(tenant, item.id(), "other", AT.plusSeconds(60), AT));
        assertTrue(admission.admitQueueItem(tenant, item.id(), "claim", AT.plusSeconds(1)));
        assertEquals(
                PipelineQueueItem.State.ADMITTED,
                admission.findQueueItem(tenant, item.id()).orElseThrow().state());
        assertFalse(admission.expireQueueItem(tenant, item.id(), AT.plusSeconds(2)));
    }

    @Test
    void resourceLockHolderLimitIsSerializedByMysqlPolicyRows() throws Exception {
        PipelineAdmissionStore admission = new JdbcPipelineAdmissionStore(jdbc, DatabaseVendor.MYSQL);
        UUID tenant = UUID.randomUUID();
        UUID firstHolder = UUID.randomUUID();
        UUID secondHolder = UUID.randomUUID();
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger acquired = new AtomicInteger();
        TransactionTemplate transaction = new TransactionTemplate(transactions);
        ExecutorService workers = Executors.newFixedThreadPool(
                2, Thread.ofPlatform().name("mysql-pipeline-store-", 0).factory());
        try {
            Future<Boolean> first = workers.submit(() -> {
                start.await();
                return transaction.execute(status -> {
                    boolean held = admission.acquireResourceLock(
                            tenant, "shared", PipelineQueueItem.SubjectType.STAGE, firstHolder, 1, AT);
                    if (held) {
                        acquired.incrementAndGet();
                    }
                    return held;
                });
            });
            Future<Boolean> second = workers.submit(() -> {
                start.await();
                return transaction.execute(status -> {
                    boolean held = admission.acquireResourceLock(
                            tenant, "shared", PipelineQueueItem.SubjectType.STAGE, secondHolder, 1, AT);
                    if (held) {
                        acquired.incrementAndGet();
                    }
                    return held;
                });
            });
            start.countDown();
            assertTrue(first.get(10, TimeUnit.SECONDS) ^ second.get(10, TimeUnit.SECONDS));
            assertEquals(1, acquired.get());
            assertTrue(admission.releaseResourceLock(tenant, "shared", firstHolder, AT.plusSeconds(1))
                    || admission.releaseResourceLock(tenant, "shared", secondHolder, AT.plusSeconds(1)));
            boolean reacquired = transaction.execute(status -> admission.acquireResourceLock(
                    tenant, "shared", PipelineQueueItem.SubjectType.STAGE, UUID.randomUUID(), 1, AT.plusSeconds(2)));
            assertTrue(reacquired);
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    void admissionPolicyReadAfterTheLockUsesTheLatestCommittedLimit() throws Exception {
        PipelineAdmissionStore admission = new JdbcPipelineAdmissionStore(jdbc, DatabaseVendor.MYSQL);
        UUID tenant = UUID.randomUUID();
        TransactionTemplate transaction = new TransactionTemplate(transactions);
        transaction.executeWithoutResult(status -> admission.lockAdmission(tenant));
        PipelineConcurrencyPolicy initial = admission
                .findPolicy(tenant, PipelineConcurrencyPolicy.Scope.TENANT, tenant.toString())
                .orElseThrow();
        CountDownLatch updated = new CountDownLatch(1);
        CountDownLatch secondSnapshot = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService workers = Executors.newFixedThreadPool(
                2, Thread.ofPlatform().name("mysql-pipeline-store-", 0).factory());
        try {
            Future<Boolean> first = workers.submit(() -> transaction.execute(status -> {
                admission.lockAdmission(tenant);
                boolean changed = admission.updatePolicy(
                        new PipelineConcurrencyPolicy(
                                tenant,
                                PipelineConcurrencyPolicy.Scope.TENANT,
                                tenant.toString(),
                                1,
                                initial.maxActiveStages(),
                                initial.weight(),
                                initial.version() + 1,
                                "mysql-test",
                                AT.plusSeconds(1)),
                        initial.version());
                updated.countDown();
                try {
                    release.await();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
                return changed;
            }));
            assertTrue(updated.await(10, TimeUnit.SECONDS));
            Future<Integer> second = workers.submit(() -> transaction.execute(status -> {
                admission.findPolicy(tenant, PipelineConcurrencyPolicy.Scope.TENANT, tenant.toString());
                secondSnapshot.countDown();
                admission.lockAdmission(tenant);
                return admission
                        .findPolicyForUpdate(tenant, PipelineConcurrencyPolicy.Scope.TENANT, tenant.toString())
                        .orElseThrow()
                        .maxActiveRuns();
            }));
            assertTrue(secondSnapshot.await(10, TimeUnit.SECONDS));
            release.countDown();
            assertTrue(first.get(10, TimeUnit.SECONDS));
            assertEquals(1, second.get(10, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            workers.shutdownNow();
        }
    }

    @Test
    void chainEdgesAndEventClaimsRoundTripOnMysql() {
        PipelineDefinition upstream = definition();
        PipelineDefinition downstream = definition(upstream.tenantId(), "chain-downstream");
        PipelineStore pipelines = store();
        pipelines.createDefinition(upstream);
        pipelines.createDefinition(downstream);
        PipelineRun run = pipelines.createRun(upstream, run(upstream, 1)).run();
        PipelineChainStore chains = new JdbcPipelineChainStore(jdbc, DatabaseVendor.MYSQL, transactions);
        PipelineChainTrigger chain = new PipelineChainTrigger(
                UUID.randomUUID(),
                upstream.tenantId(),
                upstream.id(),
                downstream.id(),
                null,
                java.util.Map.of(),
                PipelineChainTrigger.OnStatus.SUCCEEDED,
                null,
                PipelineChainTrigger.OnBusy.SKIP,
                3600,
                null,
                true,
                "owner",
                AT,
                "owner",
                AT,
                null);
        chains.create(chain);
        assertTrue(chains.delete(upstream.tenantId(), chain.id(), AT.plusSeconds(1)));
        assertTrue(chains.find(upstream.tenantId(), chain.id()).isEmpty());
        chains.create(chain);
        assertTrue(chains.lockDownstream(upstream.tenantId(), downstream.id()));

        PipelineChainEvent event = new PipelineChainEvent(
                upstream.tenantId(),
                UUID.randomUUID(),
                chain.id(),
                upstream.id(),
                downstream.id(),
                run.id(),
                PipelineRunStatus.SUCCEEDED,
                chain.onStatus(),
                PipelineChainEvent.State.PENDING,
                null,
                null,
                0,
                AT,
                null,
                null,
                AT,
                AT);
        assertTrue(chains.createEvent(event));
        assertFalse(chains.createEvent(event));
        assertTrue(chains.claimEvent(upstream.tenantId(), event.id(), "mysql-token", AT.plusSeconds(30), AT));
        assertFalse(chains.claimEvent(upstream.tenantId(), event.id(), "other-token", AT.plusSeconds(30), AT));
    }

    @Test
    void concurrentChainEventClaimsUseSkipLockedOnMysql() throws Exception {
        UUID tenant = UUID.randomUUID();
        PipelineDefinition upstream = v2Definition(tenant);
        PipelineDefinition downstream = definition(tenant, "chain-claim-downstream");
        PipelineStore pipelines = store();
        pipelines.createDefinition(upstream);
        pipelines.createDefinition(downstream);
        PipelineRun firstRun = pipelines
                .createRun(upstream, v2Run(upstream, 1, "chain-claim-a"))
                .run();
        PipelineRun secondRun = pipelines
                .createRun(upstream, v2Run(upstream, 2, "chain-claim-b"))
                .run();
        PipelineChainStore first = new JdbcPipelineChainStore(jdbc, DatabaseVendor.MYSQL, transactions);
        PipelineChainStore second = new JdbcPipelineChainStore(jdbc, DatabaseVendor.MYSQL, transactions);
        PipelineChainTrigger chain = new PipelineChainTrigger(
                UUID.randomUUID(),
                upstream.tenantId(),
                upstream.id(),
                downstream.id(),
                null,
                java.util.Map.of(),
                PipelineChainTrigger.OnStatus.SUCCEEDED,
                null,
                PipelineChainTrigger.OnBusy.SKIP,
                3600,
                null,
                true,
                "owner",
                AT,
                "owner",
                AT,
                null);
        first.create(chain);
        PipelineChainEvent firstEvent = chainEvent(chain, firstRun);
        PipelineChainEvent secondEvent = chainEvent(chain, secondRun);
        assertTrue(first.createEvent(firstEvent));
        assertTrue(first.createEvent(secondEvent));

        ExecutorService workers = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<List<PipelineChainEvent>> left = workers.submit(() -> {
                start.await();
                return first.claimDueEvents(AT, AT.plusSeconds(30), 1000);
            });
            Future<List<PipelineChainEvent>> right = workers.submit(() -> {
                start.await();
                return second.claimDueEvents(AT, AT.plusSeconds(30), 1000);
            });
            start.countDown();
            Set<UUID> leftIds = left.get(10, TimeUnit.SECONDS).stream()
                    .map(PipelineChainEvent::id)
                    .collect(java.util.stream.Collectors.toSet());
            Set<UUID> rightIds = right.get(10, TimeUnit.SECONDS).stream()
                    .map(PipelineChainEvent::id)
                    .collect(java.util.stream.Collectors.toSet());
            assertTrue(java.util.Collections.disjoint(leftIds, rightIds));
            assertTrue(leftIds.contains(firstEvent.id()) || rightIds.contains(firstEvent.id()));
            assertTrue(leftIds.contains(secondEvent.id()) || rightIds.contains(secondEvent.id()));
        } finally {
            workers.shutdownNow();
        }
    }

    private static PipelineChainEvent chainEvent(PipelineChainTrigger chain, PipelineRun upstream) {
        return new PipelineChainEvent(
                upstream.tenantId(),
                UUID.randomUUID(),
                chain.id(),
                chain.upstreamDefinitionId(),
                chain.downstreamDefinitionId(),
                upstream.id(),
                PipelineRunStatus.SUCCEEDED,
                chain.onStatus(),
                PipelineChainEvent.State.PENDING,
                null,
                null,
                0,
                AT,
                null,
                null,
                AT,
                AT);
    }

    @Test
    void stageRetryRequestsAreUniqueAndTerminalRunsReopenOnceOnMysql() {
        PipelineDefinition definition = definition();
        PipelineStore pipelines = store();
        pipelines.createDefinition(definition);
        PipelineRun run = pipelines.createRun(definition, run(definition, 1)).run();
        UUID tenant = definition.tenantId();
        assertTrue(pipelines.claimRun(tenant, run.id(), 0, "instance", AT.plusSeconds(90), AT));
        PipelineStageRun stage = stage(run, UUID.randomUUID());
        pipelines.createStage(stage, 1);
        assertTrue(pipelines.finishRun(tenant, run.id(), 1, PipelineRunStatus.FAILED, "BUILD_FAILED", "failed", AT));
        PipelineStageRetryRequest request = new PipelineStageRetryRequest(
                UUID.randomUUID(),
                tenant,
                run.id(),
                stage.id(),
                "instance-1",
                "agent-1",
                "retry-1",
                "a".repeat(64),
                2,
                AT);

        assertTrue(pipelines.createStageRetryRequest(request));
        assertFalse(pipelines.createStageRetryRequest(request));
        assertEquals(
                request,
                pipelines.findStageRetryRequest(tenant, run.id(), "retry-1").orElseThrow());
        assertTrue(pipelines.reopenRunForStageRetry(
                tenant, run.id(), PipelineRunStatus.FAILED, "instance", AT.plusSeconds(90), AT));
        assertEquals(
                PipelineRunStatus.QUEUED,
                pipelines.findRun(tenant, run.id()).orElseThrow().status());
        assertEquals(2, pipelines.findRun(tenant, run.id()).orElseThrow().fencingToken());
        assertFalse(pipelines.reopenRunForStageRetry(
                tenant, run.id(), PipelineRunStatus.FAILED, "instance", AT.plusSeconds(90), AT));
    }

    @Test
    void selectForUpdateSerializesTwoTransactionsOnOneDefinition() throws Exception {
        PipelineDefinition definition = definition();
        PipelineStore store = store();
        store.createDefinition(definition);
        TransactionTemplate firstTx = new TransactionTemplate(transactions);
        TransactionTemplate secondTx = new TransactionTemplate(transactions);
        CountDownLatch firstLocked = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch secondLocked = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(
                2, Thread.ofPlatform().name("mysql-pipeline-store-", 0).factory());
        try {
            Future<Long> first = pool.submit(() -> firstTx.execute(status -> {
                Long next = jdbc.queryForObject(
                        "SELECT next_run_no FROM pipeline_definition WHERE tenant_id = ? AND id = ? FOR UPDATE",
                        Long.class,
                        definition.tenantId().toString(),
                        definition.id().toString());
                firstLocked.countDown();
                try {
                    assertTrue(releaseFirst.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
                return next;
            }));
            assertTrue(firstLocked.await(5, TimeUnit.SECONDS));
            Future<Long> second = pool.submit(() -> secondTx.execute(status -> {
                Long next = jdbc.queryForObject(
                        "SELECT next_run_no FROM pipeline_definition WHERE tenant_id = ? AND id = ? FOR UPDATE",
                        Long.class,
                        definition.tenantId().toString(),
                        definition.id().toString());
                secondLocked.countDown();
                return next;
            }));
            assertFalse(secondLocked.await(500, TimeUnit.MILLISECONDS), "the second reader passed the row lock");
            releaseFirst.countDown();
            assertEquals(1L, first.get(5, TimeUnit.SECONDS));
            assertEquals(1L, second.get(5, TimeUnit.SECONDS));
        } finally {
            releaseFirst.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentActiveSlotInsertsLeaveExactlyOneRun() throws Exception {
        PipelineDefinition definition = definition();
        PipelineStore store = store();
        store.createDefinition(definition);
        TransactionTemplate tx = new TransactionTemplate(transactions);
        AtomicInteger created = new AtomicInteger();
        AtomicInteger conflicts = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(
                2, Thread.ofPlatform().name("mysql-pipeline-store-", 0).factory());
        try {
            Future<?> first = pool.submit(() -> {
                try {
                    tx.executeWithoutResult(status -> {
                        if (!store.createRun(definition, run(definition, 1)).replayed()) {
                            created.incrementAndGet();
                        }
                    });
                } catch (PipelineConflictException _) {
                    conflicts.incrementAndGet();
                }
            });
            Future<?> second = pool.submit(() -> {
                try {
                    tx.executeWithoutResult(status -> {
                        if (!store.createRun(definition, run(definition, 1)).replayed()) {
                            created.incrementAndGet();
                        }
                    });
                } catch (PipelineConflictException _) {
                    conflicts.incrementAndGet();
                }
            });
            first.get(10, TimeUnit.SECONDS);
            second.get(10, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, created.get());
        assertEquals(1, conflicts.get());
        assertEquals(
                1,
                jdbc.queryForObject(
                        "SELECT COUNT(*) FROM pipeline_run WHERE tenant_id = ? AND definition_id = ?"
                                + " AND v1_active_slot = 1",
                        Integer.class,
                        definition.tenantId().toString(),
                        definition.id().toString()));
        assertEquals(
                2L,
                jdbc.queryForObject(
                        "SELECT next_run_no FROM pipeline_definition WHERE tenant_id = ? AND id = ?",
                        Long.class,
                        definition.tenantId().toString(),
                        definition.id().toString()),
                "the losing insert must roll its number increment back");
    }

    @Test
    void activeRunKeysetPagesCoverMoreThanTwoHundredRows() {
        PipelineStore store = store();
        Set<UUID> expected = new HashSet<>();
        for (int index = 0; index < 205; index++) {
            PipelineDefinition definition = definition();
            store.createDefinition(definition);
            expected.add(store.createRun(definition, run(definition, 1)).run().id());
        }

        Set<UUID> seen = new HashSet<>();
        long cursor = 0;
        UUID cursorId = null;
        while (true) {
            List<PipelineRun> page = store.activeRuns(cursor, cursorId, 200);
            page.forEach(run -> seen.add(run.id()));
            if (page.size() < 200) {
                break;
            }
            PipelineRun last = page.getLast();
            cursor = last.createdAt().toEpochMilli();
            cursorId = last.id();
        }

        assertEquals(205, expected.size());
        assertTrue(seen.containsAll(expected), "keyset pages must include every run created by this case");
    }

    @Test
    void runCreationAndSoftDeleteSerializeOnTheDefinitionRow() throws Exception {
        PipelineDefinition definition = definition();
        PipelineStore store = store();
        store.createDefinition(definition);
        TransactionTemplate tx = new TransactionTemplate(transactions);
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(
                2, Thread.ofPlatform().name("mysql-pipeline-store-", 0).factory());
        try {
            Future<PipelineRun> created = pool.submit(() -> tx.execute(status -> {
                jdbc.queryForObject(
                        "SELECT id FROM pipeline_definition WHERE tenant_id = ? AND id = ? FOR UPDATE",
                        String.class,
                        definition.tenantId().toString(),
                        definition.id().toString());
                locked.countDown();
                try {
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
                return store.createRun(definition, run(definition, 1)).run();
            }));
            assertTrue(locked.await(5, TimeUnit.SECONDS));
            Future<Boolean> deleted = pool.submit(() -> tx.execute(
                    status -> store.softDeleteDefinition(definition.tenantId(), definition.id(), AT.plusSeconds(1))));
            assertThrows(TimeoutException.class, () -> deleted.get(500, TimeUnit.MILLISECONDS));
            release.countDown();
            assertFalse(created.get(5, TimeUnit.SECONDS).isTerminal());
            assertFalse(deleted.get(5, TimeUnit.SECONDS), "the committed active run must block the soft delete");
            assertTrue(store.activeRun(definition.tenantId(), definition.id()).isPresent());
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void aSoftDeletedDefinitionRejectsNewManualRuns() {
        PipelineDefinition definition = definition();
        PipelineStore store = store();
        store.createDefinition(definition);
        assertTrue(store.softDeleteDefinition(definition.tenantId(), definition.id(), AT));

        assertThrows(PipelineNotFoundException.class, () -> store.createRun(definition, run(definition, 1)));
    }

    @Test
    void expiredLeaseCanBeTakenOverAndOldFencingTokenCannotWrite() {
        PipelineDefinition definition = definition();
        PipelineStore store = store();
        store.createDefinition(definition);
        PipelineRun run = store.createRun(definition, run(definition, 1)).run();
        assertTrue(store.claimRun(run.tenantId(), run.id(), 0, "instance-a", AT.minusSeconds(1), AT));
        assertTrue(store.recoverRun(run.tenantId(), run.id(), 1, "instance-b", AT.plusSeconds(90), AT));
        assertFalse(store.recoverRun(run.tenantId(), run.id(), 1, "instance-c", AT.plusSeconds(90), AT));

        PipelineStageRun stage = stage(run, UUID.randomUUID());
        store.createStage(stage, 2);
        assertTrue(store.startStage(run.tenantId(), stage.id(), 2, AT, AT.plusSeconds(60)));
        assertFalse(store.finishStage(
                run.tenantId(), run.id(), stage.id(), 1, PipelineStageStatus.CANCELLED, null, null, null, AT));
        assertThrows(
                PipelineConflictException.class,
                () -> store.appendLog(run.tenantId(), run.id(), stage.id(), 1, 1, 1, "stale\n", 6, AT));
        assertTrue(store.finishStage(
                run.tenantId(), run.id(), stage.id(), 2, PipelineStageStatus.SUCCEEDED, null, null, null, AT));
    }

    @Test
    void recoveryAckClosesTheStageButNeverRewritesTheAbnormalRun() {
        PipelineDefinition definition = definition();
        PipelineStore store = store();
        store.createDefinition(definition);
        PipelineRun run = store.createRun(definition, run(definition, 1)).run();
        assertTrue(store.claimRun(run.tenantId(), run.id(), 0, "instance-a", AT.plusSeconds(90), AT));
        UUID agent = UUID.randomUUID();
        PipelineStageRun stage = stage(run, agent);
        store.createStage(stage, 1);
        assertTrue(store.startStage(run.tenantId(), stage.id(), 1, AT, AT.plusSeconds(60)));
        assertTrue(store.requestRunCancel(run.tenantId(), run.id(), AT.plusSeconds(60), AT));
        assertTrue(store.requestStageCancel(run.tenantId(), stage.id(), "recovery-token", AT));
        assertTrue(store.finishRun(
                run.tenantId(), run.id(), 1, PipelineRunStatus.ABNORMAL, "STALE_LEASE", "recovered", AT));

        assertEquals(
                1, store.runsAwaitingCancelAckForAgent(run.tenantId(), agent).size());
        assertTrue(store.acknowledgeStageCancel(
                run.tenantId(),
                run.id(),
                stage.id(),
                1,
                "recovery-token",
                PipelineCancelResult.ALREADY_EXITED,
                true,
                false,
                AT.plusSeconds(1)));
        assertTrue(store.runsAwaitingCancelAckForAgent(run.tenantId(), agent).isEmpty());
        assertEquals(
                PipelineRunStatus.ABNORMAL,
                store.findRun(run.tenantId(), run.id()).orElseThrow().status());
        assertEquals(
                PipelineStageStatus.CANCELLED,
                store.findStage(run.tenantId(), stage.id()).orElseThrow().status());
    }

    @Test
    void migrationCreatesPipelineTablesAndCancellationColumns() throws SQLException {
        assertEquals("MySQL", dataSource.getConnection().getMetaData().getDatabaseProductName());
        assertTrue(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = ?",
                        Integer.class,
                        "pipeline_stage_log_chunk")
                > 0);
        assertTrue(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = ? AND column_name = ?",
                        Integer.class,
                        "build_run",
                        "cancel_ack_result")
                > 0);
        assertTrue(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = ? AND column_name = ?",
                        Integer.class,
                        "pipeline_notification_delivery",
                        "send_started_at_epoch_millis")
                > 0);
        PipelineDefinition definition = definition();
        PipelineStore store = store();
        store.createDefinition(definition);
        PipelineRun run = store.createRun(definition, run(definition, 1)).run();
        PipelineStageRun stage = stage(run, UUID.randomUUID());
        store.createStage(stage, 0);
        UUID definitionStageId = definition.stages().getFirst().id();
        jdbc.update(
                "UPDATE pipeline_stage_run SET stage_definition_id = ? WHERE tenant_id = ? AND id = ?",
                definitionStageId.toString(),
                definition.tenantId().toString(),
                stage.id().toString());
        jdbc.update(
                "DELETE FROM pipeline_stage_definition WHERE tenant_id = ? AND id = ?",
                definition.tenantId().toString(),
                definitionStageId.toString());
        assertNull(jdbc.queryForObject(
                "SELECT stage_definition_id FROM pipeline_stage_run WHERE tenant_id = ? AND id = ?",
                String.class,
                definition.tenantId().toString(),
                stage.id().toString()));
    }

    @Test
    void phaseTwoTriggerApprovalAndTemplateStoresUseMySqlConstraints() {
        PipelineDefinition definition = definition();
        PipelineStore pipelines = store();
        pipelines.createDefinition(definition);
        UUID tenant = definition.tenantId();

        JdbcPipelineTriggerStore triggers = new JdbcPipelineTriggerStore(jdbc);
        triggers.upsertCron(tenant, definition.id(), "*/5 * * * *", "UTC", true, 0, AT, AT);
        PipelineTrigger cron = triggers.triggers(tenant, definition.id()).getFirst();
        assertTrue(triggers.claimCron(tenant, cron.id(), AT, AT, AT.plusSeconds(60), "cron-owner"));
        assertFalse(triggers.claimCron(tenant, cron.id(), AT, AT, AT.plusSeconds(60), "cron-other"));
        assertTrue(triggers.completeCron(tenant, cron.id(), AT, "cron-owner", AT.plusSeconds(300), AT, null, AT));
        triggers.upsertHook(tenant, definition.id(), true, 60, new SealedSecret("v1:cipher", 1), AT);
        PipelineTrigger hook = triggers.findHook(triggers.triggers(tenant, definition.id()).stream()
                        .filter(row -> row.kind() == PipelineTriggerKind.HOOK)
                        .findFirst()
                        .orElseThrow()
                        .id())
                .orElseThrow();
        assertTrue(triggers.reserveHookRequest(tenant, hook.id(), "event-1", AT.getEpochSecond(), "a".repeat(64), AT));
        assertFalse(triggers.reserveHookRequest(tenant, hook.id(), "event-1", AT.getEpochSecond(), "a".repeat(64), AT));
        assertTrue(triggers.claimHook(tenant, hook.id(), AT, 60));
        assertFalse(triggers.claimHook(tenant, hook.id(), AT.plusSeconds(1), 60));
        assertTrue(triggers.rotateHookSecret(tenant, hook.id(), new SealedSecret("v2:cipher", 2), AT));

        JdbcPipelineTemplateStore templateStore = new JdbcPipelineTemplateStore(jdbc);
        PipelineDefinitionSnapshot snapshot = PipelineDefinitionSnapshot.of(definition);
        PipelineTemplate template = new PipelineTemplate(
                UUID.randomUUID(), tenant, "mysql-template", "", 1, snapshot.stages(), "owner", "owner", AT, AT, null);
        templateStore.create(template);
        PipelineTemplate updated = new PipelineTemplate(
                template.id(),
                tenant,
                template.name(),
                template.description(),
                2,
                template.stages(),
                template.createdBy(),
                template.updatedBy(),
                template.createdAt(),
                AT.plusSeconds(1),
                null);
        assertTrue(templateStore.update(updated, 1));
        assertEquals(2, templateStore.find(tenant, template.id()).orElseThrow().templateVersion());
        assertTrue(templateStore.softDelete(tenant, template.id(), AT.plusSeconds(2)));
        assertTrue(templateStore.find(tenant, template.id()).isEmpty());

        PipelineRun run = pipelines.createRun(definition, run(definition, 1)).run();
        assertTrue(pipelines.claimRun(tenant, run.id(), 0, "instance", AT.plusSeconds(90), AT));
        PipelineStageRun stage = stage(run, UUID.randomUUID());
        pipelines.createStage(stage, 1);
        assertTrue(pipelines.startStage(tenant, stage.id(), 1, AT, AT.plusSeconds(60)));
        assertTrue(pipelines.pauseForApproval(
                tenant, run.id(), stage.id(), 1, AT.plusSeconds(60), AT.plusSeconds(120), AT));
        JdbcPipelineApprovalStore approvals = new JdbcPipelineApprovalStore(jdbc, DatabaseVendor.MYSQL);
        PipelineApproval approval = new PipelineApproval(
                UUID.randomUUID(),
                tenant,
                stage.id(),
                PipelineApprovalStatus.PENDING,
                AT,
                AT.plusSeconds(60),
                List.of(UUID.randomUUID()),
                null,
                null,
                null);
        approvals.create(approval, 1);
        assertTrue(approvals.decide(
                tenant,
                stage.id(),
                PipelineApprovalStatus.PENDING,
                PipelineApprovalStatus.APPROVED,
                "owner",
                "approved",
                AT.plusSeconds(1),
                1));
        assertEquals(
                PipelineApprovalStatus.APPROVED,
                approvals.find(tenant, stage.id()).orElseThrow().status());
        UUID approver = UUID.randomUUID();
        PipelineApprovalVote vote = new PipelineApprovalVote(
                tenant, approval.id(), approver, PipelineApprovalVote.Decision.APPROVE, "ok", AT.plusSeconds(1));
        assertTrue(approvals.castVote(vote));
        assertFalse(approvals.castVote(vote));
        assertEquals(1, approvals.votes(tenant, approval.id()).size());
    }

    @Test
    void definitionRevisionsPageParseAndPruneOnMysql() {
        PipelineDefinition definition = definition();
        store().createDefinition(definition);
        JdbcPipelineDefinitionRevisionStore revisions =
                new JdbcPipelineDefinitionRevisionStore(jdbc, DatabaseVendor.MYSQL);
        for (int version = 1; version <= 3; version++) {
            revisions.create(new PipelineDefinitionRevision(
                    definition.tenantId(),
                    definition.id(),
                    version,
                    PipelineJson.writeSnapshot(PipelineDefinitionSnapshot.ofAll(definition)),
                    "change-" + version,
                    "owner",
                    AT.plusSeconds(version)));
        }
        assertEquals(
                List.of(3, 2),
                revisions.revisions(definition.tenantId(), definition.id(), null, 2, 0).stream()
                        .map(PipelineDefinitionRevision::version)
                        .toList());
        assertEquals(2, revisions.count(definition.tenantId(), definition.id(), 3L));
        assertEquals(
                "release",
                revisions
                        .findSnapshot(definition.tenantId(), definition.id(), 1)
                        .orElseThrow()
                        .name());
        assertEquals(1, revisions.deleteOlderThan(definition.tenantId(), definition.id(), AT.plusSeconds(2)));
        assertEquals(1, revisions.deleteExcess(definition.tenantId(), definition.id(), 1));
        assertEquals(1, revisions.count(definition.tenantId(), definition.id(), null));
        assertEquals(
                3,
                revisions
                        .find(definition.tenantId(), definition.id(), 3)
                        .orElseThrow()
                        .version());
    }

    @Test
    void v2RunsOnOneConcurrencyKeyTakeDistinctSlotsAndReleaseThem() {
        PipelineStore store = store();
        UUID tenant = UUID.randomUUID();
        PipelineDefinition definition = v2Definition(tenant);
        store.createDefinition(definition);

        PipelineRun first =
                store.createRun(definition, v2Run(definition, 1, "deploy-prod")).run();
        PipelineRun second =
                store.createRun(definition, v2Run(definition, 2, "deploy-prod")).run();
        assertTrue(store.claimRun(tenant, first.id(), 0, "instance-a", AT.plusSeconds(90), AT));
        assertTrue(store.claimRun(tenant, second.id(), 0, "instance-a", AT.plusSeconds(90), AT));
        assertEquals(List.of(1, 2), activeSlots(tenant));

        assertTrue(store.finishRun(tenant, first.id(), 1, PipelineRunStatus.SUCCEEDED, null, null, AT));
        assertEquals(List.of(2), activeSlots(tenant));

        PipelineRun third =
                store.createRun(definition, v2Run(definition, 3, "deploy-prod")).run();
        assertTrue(store.claimRun(tenant, third.id(), 0, "instance-a", AT.plusSeconds(90), AT));
        assertEquals(List.of(1, 2), activeSlots(tenant));
    }

    @Test
    void theV2ActiveSlotIndexRefusesADuplicateSlotOnMysql() {
        PipelineStore store = store();
        UUID tenant = UUID.randomUUID();
        PipelineDefinition definition = v2Definition(tenant);
        store.createDefinition(definition);
        PipelineRun first =
                store.createRun(definition, v2Run(definition, 1, "deploy-prod")).run();
        PipelineRun second =
                store.createRun(definition, v2Run(definition, 2, "deploy-prod")).run();
        assertTrue(store.claimRun(tenant, first.id(), 0, "instance-a", AT.plusSeconds(90), AT));
        assertTrue(store.claimRun(tenant, second.id(), 0, "instance-a", AT.plusSeconds(90), AT));
        assertEquals(List.of(1, 2), activeSlots(tenant));

        assertThrows(
                DataAccessException.class,
                () -> jdbc.update(
                        "UPDATE pipeline_run SET active_slot = 1 WHERE tenant_id = ? AND id = ?",
                        tenant.toString(),
                        second.id().toString()),
                "uq_pipeline_run_key_active must refuse two active runs on the same slot");
    }

    private static List<Integer> activeSlots(UUID tenant) {
        return jdbc.queryForList(
                "SELECT active_slot FROM pipeline_run WHERE tenant_id = ? AND active_slot IS NOT NULL"
                        + " ORDER BY active_slot",
                Integer.class,
                tenant.toString());
    }

    private static PipelineDefinition v2Definition(UUID tenant) {
        UUID id = UUID.randomUUID();
        PipelineStageConfig config = PipelineStageConfig.build(UUID.randomUUID());
        PipelineStageDefinition stage = new PipelineStageDefinition(
                UUID.randomUUID(),
                tenant,
                id,
                "build-app",
                PipelineStageKind.BUILD,
                0,
                1,
                config,
                PipelineJson.writeConfig(config),
                PipelineFailurePolicy.STOP_BRANCH,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                AT,
                AT,
                List.of(),
                new PipelineStageOrchestration(
                        null,
                        com.lightningpom.core.pipeline.PipelineJoin.all(),
                        null,
                        null,
                        null,
                        null,
                        List.of(),
                        null,
                        null));
        return new PipelineDefinition(
                id,
                tenant,
                "v2-slots",
                "",
                true,
                1,
                1,
                "owner",
                AT,
                "owner",
                AT,
                null,
                List.of(stage),
                new PipelineDefinitionOptions(2, 16, 200, PipelineFailurePolicy.STOP_BRANCH, 86400, List.of(), null));
    }

    private static PipelineRun v2Run(PipelineDefinition definition, long runNo, String concurrencyKey) {
        UUID id = UUID.randomUUID();
        PipelineDefinitionSnapshot snapshot = PipelineDefinitionSnapshot.of(definition);
        PipelineRunExecution execution = PipelineRunExecution.v2(
                        concurrencyKey, "{}", PipelineQueueState.WAITING, 5, AT, AT.plusSeconds(3600))
                .withRootRunId(id);
        return new PipelineRun(
                id,
                definition.tenantId(),
                definition.id(),
                1,
                PipelineJson.writeSnapshot(snapshot),
                runNo,
                PipelineRunStatus.QUEUED,
                PipelineTriggerSource.MANUAL,
                "owner",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                0,
                AT,
                AT,
                execution);
    }

    private static PipelineStore store() {
        return new JdbcPipelineStore(jdbc, DatabaseVendor.MYSQL, transactions);
    }

    private static PipelineDefinition definition() {
        return definition(UUID.randomUUID(), "release");
    }

    private static PipelineDefinition definition(UUID tenant, String name) {
        UUID id = UUID.randomUUID();
        PipelineStageConfig config = PipelineStageConfig.build(UUID.randomUUID());
        PipelineStageDefinition stage = new PipelineStageDefinition(
                UUID.randomUUID(),
                tenant,
                id,
                "build-app",
                PipelineStageKind.BUILD,
                0,
                1,
                config,
                PipelineJson.writeConfig(config),
                PipelineFailurePolicy.STOP,
                PipelineRunIf.ON_SUCCESS,
                2100,
                true,
                null,
                AT,
                AT);
        return new PipelineDefinition(id, tenant, name, "", true, 1, 1, "owner", AT, "owner", AT, null, List.of(stage));
    }

    private static PipelineRun run(PipelineDefinition definition, long runNo) {
        PipelineDefinitionSnapshot snapshot = PipelineDefinitionSnapshot.of(definition);
        return new PipelineRun(
                UUID.randomUUID(),
                definition.tenantId(),
                definition.id(),
                1,
                PipelineJson.writeSnapshot(snapshot),
                runNo,
                PipelineRunStatus.QUEUED,
                PipelineTriggerSource.MANUAL,
                "owner",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                AT.plusSeconds(60),
                null,
                0,
                AT,
                AT);
    }

    private static PipelineStageRun stage(PipelineRun run, UUID runner) {
        PipelineStageConfig config = PipelineStageConfig.build(UUID.randomUUID());
        return new PipelineStageRun(
                UUID.randomUUID(),
                run.tenantId(),
                run.id(),
                null,
                "build-app",
                1,
                "",
                PipelineTargetKind.RUNNER,
                null,
                PipelineStageStatus.QUEUED,
                1,
                PipelineJson.writeConfig(config),
                "{}",
                null,
                null,
                null,
                null,
                null,
                null,
                runner,
                1,
                0,
                0,
                false,
                0,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                AT,
                AT);
    }
}
