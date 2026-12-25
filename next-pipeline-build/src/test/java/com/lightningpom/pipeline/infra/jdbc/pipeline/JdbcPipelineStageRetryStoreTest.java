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
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineJson;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueState;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageExecution;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRetryRequest;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

class JdbcPipelineStageRetryStoreTest {

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final Instant NOW = Instant.parse("2026-11-28T10:00:00Z");

    @Test
    void retryRequestsReopenAndResetAreCasGuarded(@TempDir Path dir) {
        try (Fixture fixture = new Fixture(dir.resolve("stage-retry.db"))) {
            PipelineStore store = fixture.store;
            PipelineDefinition definition = definition();
            store.createDefinition(definition);
            PipelineRun run = store.createRun(definition, run(definition)).run();
            assertTrue(store.claimRun(TENANT.value(), run.id(), 0, "instance", NOW.plusSeconds(90), NOW));
            run = store.findRun(TENANT.value(), run.id()).orElseThrow();
            PipelineStageRun target = aggregate(run, "target", PipelineStageStatus.FAILED);
            PipelineStageRun descendant = aggregate(run, "descendant", PipelineStageStatus.SKIPPED);
            store.createStage(target, run.fencingToken());
            store.createStage(descendant, run.fencingToken());
            assertTrue(store.finishRun(
                    TENANT.value(), run.id(), run.fencingToken(), PipelineRunStatus.FAILED, "FAILED", "failed", NOW));
            assertTrue(store.runStageSnapshots(TENANT.value(), run.id()).isEmpty());

            PipelineStageRetryRequest request = new PipelineStageRetryRequest(
                    UUID.randomUUID(),
                    TENANT.value(),
                    run.id(),
                    target.id(),
                    "",
                    "",
                    "retry-1",
                    "a".repeat(64),
                    2,
                    NOW);
            assertTrue(store.createStageRetryRequest(request));
            assertFalse(store.createStageRetryRequest(request));
            assertEquals(
                    request,
                    store.findStageRetryRequest(TENANT.value(), run.id(), "retry-1")
                            .orElseThrow());

            assertTrue(store.reopenRunForStageRetry(
                    TENANT.value(), run.id(), PipelineRunStatus.FAILED, "instance", NOW.plusSeconds(90), NOW));
            PipelineRun reopened = store.findRun(TENANT.value(), run.id()).orElseThrow();
            assertEquals(PipelineRunStatus.QUEUED, reopened.status());
            assertEquals(2, reopened.fencingToken());
            assertNull(reopened.execution().queueExpiresAt());
            assertEquals("{}", reopened.execution().outputsJson());
            assertFalse(store.reopenRunForStageRetry(
                    TENANT.value(), run.id(), PipelineRunStatus.FAILED, "instance", NOW.plusSeconds(90), NOW));

            assertFalse(store.resetStageForRetry(
                    TENANT.value(), run.id(), target.id(), 1, PipelineStageStatus.QUEUED, NOW, "{}", NOW));
            assertTrue(store.resetStageForRetry(
                    TENANT.value(), run.id(), target.id(), 2, PipelineStageStatus.QUEUED, NOW, "{}", NOW));
            assertFalse(store.resetStageForRetry(
                    TENANT.value(), run.id(), target.id(), 2, PipelineStageStatus.QUEUED, NOW, "{}", NOW));
            assertTrue(store.resetStageForRetry(
                    TENANT.value(), run.id(), descendant.id(), 2, PipelineStageStatus.PENDING, null, "{}", NOW));
            PipelineStageRun reset =
                    store.findStage(TENANT.value(), target.id()).orElseThrow();
            assertEquals(PipelineStageStatus.QUEUED, reset.status());
            assertEquals(PipelineQueueState.WAITING, reset.execution().queueState());
            assertNull(reset.endedAt());
            assertEquals(
                    PipelineStageStatus.PENDING,
                    store.findStage(TENANT.value(), descendant.id())
                            .orElseThrow()
                            .status());
            assertEquals(
                    PipelineQueueState.WAITING,
                    store.findStage(TENANT.value(), descendant.id())
                            .orElseThrow()
                            .execution()
                            .queueState());

            assertTrue(store.setStageInstancePlan(TENANT.value(), target.id(), "{\"instances\":[]}", NOW));
            assertEquals(
                    "{\"instances\":[]}",
                    store.findStage(TENANT.value(), target.id())
                            .orElseThrow()
                            .execution()
                            .matrixValuesJson());
        }
    }

    private static PipelineDefinition definition() {
        return new PipelineDefinition(
                UUID.randomUUID(),
                TENANT.value(),
                "retry",
                "",
                true,
                1,
                1,
                "owner",
                NOW,
                "owner",
                NOW,
                null,
                List.of());
    }

    private static PipelineRun run(PipelineDefinition definition) {
        return new PipelineRun(
                UUID.randomUUID(),
                TENANT.value(),
                definition.id(),
                1,
                PipelineJson.writeSnapshot(PipelineDefinitionSnapshot.of(definition)),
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
                NOW,
                NOW);
    }

    private static PipelineStageRun aggregate(PipelineRun run, String key, PipelineStageStatus status) {
        return PipelineStageRun.aggregate(
                TENANT.value(), run.id(), key, status, NOW, PipelineStageExecution.aggregate(1, null));
    }

    private static final class Fixture implements AutoCloseable {
        private final HikariDataSource dataSource;
        private final PipelineStore store;

        private Fixture(Path database) {
            HikariConfig config = new HikariConfig();
            config.setJdbcUrl("jdbc:sqlite:" + database);
            config.setMaximumPoolSize(4);
            dataSource = new HikariDataSource(config);
            new FlywayMigrator(dataSource);
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            store = new JdbcPipelineStore(jdbc, DatabaseVendor.SQLITE, new DataSourceTransactionManager(dataSource));
        }

        @Override
        public void close() {
            dataSource.close();
        }
    }
}
