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
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.pipeline.core.pipeline.PipelineAdmissionStore;
import com.lightningpom.pipeline.core.pipeline.PipelineConcurrencyPolicy;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueItem;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueState;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunExecution;
import com.lightningpom.pipeline.core.pipeline.PipelineStageExecution;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.pipeline.core.pipeline.PipelineTargetKind;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

class JdbcPipelineAdmissionStoreTest {

    private static final Instant AT = Instant.parse("2026-11-29T10:00:00Z");

    @Test
    void queueItemsClaimAdmitExpireAndRemainTenantScoped(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("admission.db"))) {
            PipelineAdmissionStore store = store(fixture.jdbc());
            UUID tenant = UUID.randomUUID();
            UUID run = UUID.randomUUID();
            PipelineQueueItem item = item(tenant, run);
            store.createQueueItem(item);

            assertEquals(item, store.findQueueItem(tenant, item.id()).orElseThrow());
            assertTrue(store.findQueueItem(UUID.randomUUID(), item.id()).isEmpty());
            assertEquals(1, store.countWaitingQueueItems(tenant));
            assertFalse(store.admitQueueItem(tenant, item.id(), "wrong", AT));
            assertTrue(store.claimQueueItem(tenant, item.id(), "claim", AT.plusSeconds(30), AT));
            assertFalse(store.claimQueueItem(tenant, item.id(), "other", AT.plusSeconds(30), AT));
            assertTrue(store.admitQueueItem(tenant, item.id(), "claim", AT.plusSeconds(1)));
            assertEquals(
                    PipelineQueueItem.State.ADMITTED,
                    store.findQueueItem(tenant, item.id()).orElseThrow().state());
            assertFalse(store.expireQueueItem(tenant, item.id(), AT.plusSeconds(2)));
            assertTrue(store.cancelQueueItem(tenant, item.id(), AT.plusSeconds(2)));
            assertEquals(
                    PipelineQueueItem.State.CANCELLED,
                    store.findQueueItem(tenant, item.id()).orElseThrow().state());
        }
    }

    @Test
    void pagesAThousandWaitingItemsWithoutLosingTheTail(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("thousand.db"))) {
            JdbcTemplate jdbc = fixture.jdbc();
            PipelineAdmissionStore store = store(jdbc);
            UUID tenant = UUID.randomUUID();
            List<Object[]> rows = new java.util.ArrayList<>();
            for (int index = 0; index < 1000; index++) {
                UUID run = UUID.randomUUID();
                rows.add(new Object[] {
                    tenant.toString(),
                    UUID.randomUUID().toString(),
                    "RUN",
                    run.toString(),
                    run.toString(),
                    null,
                    "definition:" + run,
                    index % 10,
                    "WAITING",
                    AT.plusMillis(index).toEpochMilli(),
                    AT.plusSeconds(3600).toEpochMilli(),
                    null,
                    null,
                    AT.toEpochMilli(),
                    AT.toEpochMilli()
                });
            }
            jdbc.batchUpdate(
                    "INSERT INTO pipeline_queue_item (tenant_id, id, subject_type, subject_id, run_id,"
                            + " stage_run_id, concurrency_key, priority, state, queued_at_epoch_millis,"
                            + " expires_at_epoch_millis, claim_token, claim_expires_at_epoch_millis,"
                            + " created_at_epoch_millis, updated_at_epoch_millis)"
                            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    rows);

            assertEquals(1000, store.countQueueItems(tenant, PipelineQueueItem.State.WAITING));
            assertEquals(
                    1000,
                    store.queueItems(tenant, PipelineQueueItem.State.WAITING, 1000, 0)
                            .size());
            assertEquals(
                    200,
                    store.queueItems(tenant, PipelineQueueItem.State.WAITING, 200, 800)
                            .size());
            assertEquals(
                    0,
                    store.queueItems(tenant, PipelineQueueItem.State.WAITING, 1, 0)
                            .getFirst()
                            .priority());
        }
    }

    @Test
    void resourceLocksAreExclusiveAndReleaseCleanly(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("locks.db"))) {
            PipelineAdmissionStore store = store(fixture.jdbc());
            UUID tenant = UUID.randomUUID();
            UUID first = UUID.randomUUID();
            UUID second = UUID.randomUUID();
            assertTrue(store.acquireResourceLock(tenant, "deploy", PipelineQueueItem.SubjectType.STAGE, first, 1, AT));
            assertFalse(
                    store.acquireResourceLock(tenant, "deploy", PipelineQueueItem.SubjectType.STAGE, second, 1, AT));
            assertTrue(store.releaseResourceLock(tenant, "deploy", first, AT.plusSeconds(1)));
            assertTrue(store.acquireResourceLock(
                    tenant, "deploy", PipelineQueueItem.SubjectType.STAGE, second, 1, AT.plusSeconds(2)));
        }
    }

    @Test
    void resourceLocksHonorTheConfiguredHolderLimit(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("lock-limit.db"))) {
            PipelineAdmissionStore store = store(fixture.jdbc());
            UUID tenant = UUID.randomUUID();
            UUID first = UUID.randomUUID();
            UUID second = UUID.randomUUID();
            UUID third = UUID.randomUUID();
            assertTrue(store.acquireResourceLock(tenant, "deploy", PipelineQueueItem.SubjectType.STAGE, first, 2, AT));
            assertTrue(store.acquireResourceLock(tenant, "deploy", PipelineQueueItem.SubjectType.STAGE, second, 2, AT));
            assertFalse(store.acquireResourceLock(tenant, "deploy", PipelineQueueItem.SubjectType.STAGE, third, 2, AT));
        }
    }

    @Test
    void globalQueueViewsAndSubjectTransitionsRemainCasGuarded(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("subject-transitions.db"))) {
            JdbcTemplate jdbc = fixture.jdbc();
            PipelineAdmissionStore admission = store(jdbc);
            PipelineStore pipelines = new JdbcPipelineStore(
                    jdbc, DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
            UUID tenant = UUID.randomUUID();
            PipelineDefinition definition = new PipelineDefinition(
                    UUID.randomUUID(), tenant, "admission", "", true, 1, 1, "owner", AT, "owner", AT, null, List.of());
            pipelines.createDefinition(definition);
            PipelineRun run = pipelines
                    .createRun(
                            definition,
                            new PipelineRun(
                                    UUID.randomUUID(),
                                    tenant,
                                    definition.id(),
                                    1,
                                    "{}",
                                    1,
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
                                    PipelineRunExecution.v1Defaults()))
                    .run();
            PipelineQueueItem item = item(tenant, run.id());
            admission.createQueueItem(item);

            assertEquals(item, admission.findQueueItemGlobally(item.id()).orElseThrow());
            assertEquals(
                    1,
                    admission
                            .allQueueItems(PipelineQueueItem.State.WAITING, 10, 0)
                            .size());
            assertEquals(1, admission.countAllQueueItems(PipelineQueueItem.State.WAITING));
            assertTrue(admission.admitSubject(tenant, PipelineQueueItem.SubjectType.RUN, run.id(), AT));
            assertEquals(
                    PipelineQueueState.ADMITTED,
                    pipelines
                            .findRun(tenant, run.id())
                            .orElseThrow()
                            .execution()
                            .queueState());

            PipelineStageRun stage = stage(run, UUID.randomUUID());
            pipelines.createStage(stage, run.fencingToken());
            assertTrue(admission.admitSubject(tenant, PipelineQueueItem.SubjectType.STAGE, stage.id(), AT));
            assertEquals(
                    PipelineQueueState.ADMITTED,
                    pipelines
                            .findStage(tenant, stage.id())
                            .orElseThrow()
                            .execution()
                            .queueState());
            assertTrue(admission.expireSubject(
                    tenant, PipelineQueueItem.SubjectType.STAGE, stage.id(), AT.plusSeconds(1)));
            assertEquals(
                    PipelineQueueState.EXPIRED,
                    pipelines
                            .findStage(tenant, stage.id())
                            .orElseThrow()
                            .execution()
                            .queueState());
        }
    }

    @Test
    void releasesEveryResourceLockHeldByARun(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("release-run-locks.db"))) {
            JdbcTemplate jdbc = fixture.jdbc();
            PipelineAdmissionStore store = store(jdbc);
            PipelineStore pipelines = new JdbcPipelineStore(
                    jdbc, DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
            UUID tenant = UUID.randomUUID();
            PipelineDefinition definition = new PipelineDefinition(
                    UUID.randomUUID(), tenant, "locks", "", true, 1, 1, "owner", AT, "owner", AT, null, List.of());
            pipelines.createDefinition(definition);
            PipelineRun run = pipelines
                    .createRun(
                            definition,
                            new PipelineRun(
                                    UUID.randomUUID(),
                                    tenant,
                                    definition.id(),
                                    1,
                                    "{}",
                                    1,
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
                                    PipelineRunExecution.v1Defaults()))
                    .run();
            UUID first = UUID.randomUUID();
            UUID second = UUID.randomUUID();
            pipelines.createStage(stage(run, first), run.fencingToken());
            pipelines.createStage(stage(run, second), run.fencingToken());
            assertTrue(store.acquireResourceLock(tenant, "deploy", PipelineQueueItem.SubjectType.STAGE, first, 1, AT));
            assertTrue(store.acquireResourceLock(tenant, "test", PipelineQueueItem.SubjectType.STAGE, second, 1, AT));
            assertEquals(2, store.releaseResourceLocksForRun(tenant, run.id(), AT.plusSeconds(1)));
        }
    }

    @Test
    void policiesUseOptimisticVersions(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("policies.db"))) {
            PipelineAdmissionStore store = store(fixture.jdbc());
            UUID tenant = UUID.randomUUID();
            PipelineConcurrencyPolicy policy = PipelineConcurrencyPolicy.defaults(
                    tenant, PipelineConcurrencyPolicy.Scope.TENANT, tenant.toString());
            store.savePolicy(policy);
            PipelineConcurrencyPolicy changed =
                    new PipelineConcurrencyPolicy(tenant, policy.scope(), policy.scopeKey(), 7, 11, 3, 2, "admin", AT);
            assertTrue(store.updatePolicy(changed, 1));
            assertFalse(store.updatePolicy(changed, 1));
            assertEquals(
                    2,
                    store.findPolicy(tenant, policy.scope(), policy.scopeKey())
                            .orElseThrow()
                            .version());
        }
    }

    private static PipelineAdmissionStore store(JdbcTemplate jdbc) {
        return new JdbcPipelineAdmissionStore(jdbc, DatabaseVendor.SQLITE);
    }

    private static PipelineStageRun stage(PipelineRun run, UUID id) {
        return new PipelineStageRun(
                id,
                run.tenantId(),
                run.id(),
                null,
                "build-" + id,
                1,
                "",
                PipelineTargetKind.RUNNER,
                null,
                PipelineStageStatus.QUEUED,
                1,
                "{}",
                "{}",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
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
                AT,
                AT,
                AT,
                AT,
                PipelineStageExecution.attemptDefaults());
    }

    private static PipelineQueueItem item(UUID tenant, UUID run) {
        return new PipelineQueueItem(
                UUID.randomUUID(),
                tenant,
                PipelineQueueItem.SubjectType.RUN,
                run,
                run,
                null,
                "definition:" + run,
                5,
                PipelineQueueItem.State.WAITING,
                AT,
                AT.plusSeconds(3600),
                null,
                null,
                AT,
                AT);
    }
}
