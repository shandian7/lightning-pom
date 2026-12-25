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
package com.lightningpom.pipeline.controlplane.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineJson;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineRunIf;
import com.lightningpom.pipeline.core.pipeline.PipelineStageConfig;
import com.lightningpom.pipeline.core.pipeline.PipelineStageDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineStageLogChunk;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.pipeline.core.pipeline.PipelineTargetKind;
import com.lightningpom.pipeline.infra.jdbc.pipeline.JdbcPipelineStore;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.FlywayMigrator;
import com.lightningpom.platform.infra.jdbc.tx.SpringUnitOfWork;
import com.lightningpom.protocol.BuildLogStream;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

class PipelineLogSinkTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant AT = Instant.parse("2026-11-26T00:00:00Z");

    @TempDir
    Path directory;

    @Test
    void exceedingTheBudgetWritesAVisibleMarkerAndAdvancesTheCursor() throws Exception {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:sqlite:" + directory.resolve("logs.db"));
        config.setMaximumPoolSize(2);
        try (HikariDataSource dataSource = new HikariDataSource(config)) {
            new FlywayMigrator(dataSource);
            DataSourceTransactionManager transactions = new DataSourceTransactionManager(dataSource);
            PipelineStore store =
                    new JdbcPipelineStore(new JdbcTemplate(dataSource), DatabaseVendor.SQLITE, transactions);
            SpringUnitOfWork unitOfWork = new SpringUnitOfWork(transactions);
            Clock clock = Clock.fixed(AT, ZoneOffset.UTC);
            PipelineDefinition definition = definition();
            store.createDefinition(definition);
            PipelineRun run = store.createRun(
                            definition,
                            new PipelineRun(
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
                                    AT,
                                    AT))
                    .run();
            PipelineStageRun stage = stage(run);
            store.createStage(stage, run.fencingToken());
            PipelineLogSink sink = new PipelineLogSink(store, store, store, unitOfWork, clock, 300);

            sink.write(run, stage, BuildLogStream.STDOUT, "a".repeat(150));
            sink.write(run, stage, BuildLogStream.STDOUT, "b".repeat(150));

            PipelineStageRun stored =
                    store.findStage(TENANT.value(), stage.id()).orElseThrow();
            assertTrue(stored.logTruncated());
            assertEquals(3, stored.logCursor());
            List<PipelineStageLogChunk> chunks = store.logs(TENANT.value(), stage.id(), null, 1, 10);
            assertEquals(2, chunks.size());
            assertEquals(1, chunks.getFirst().seqStart());
            assertEquals(2, chunks.getLast().seqStart());
            assertTrue(chunks.getLast().content().contains("log truncated: max bytes per stage reached"));

            assertTrue(store.finishRun(
                    TENANT.value(), run.id(), run.fencingToken(), PipelineRunStatus.CANCELLED, null, null, AT));
            sink.write(run, stage, BuildLogStream.STDOUT, "late output");
            assertEquals(
                    3, store.findStage(TENANT.value(), stage.id()).orElseThrow().logCursor());
            assertEquals(2, store.logs(TENANT.value(), stage.id(), null, 1, 10).size());
        }
    }

    @Test
    void readsOneHundredThousandLogLinesThroughBoundedChunks() throws Exception {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:sqlite:" + directory.resolve("hundred-thousand-logs.db"));
        config.setMaximumPoolSize(2);
        try (HikariDataSource dataSource = new HikariDataSource(config)) {
            new FlywayMigrator(dataSource);
            DataSourceTransactionManager transactions = new DataSourceTransactionManager(dataSource);
            SpringUnitOfWork unitOfWork = new SpringUnitOfWork(transactions);
            PipelineStore store =
                    new JdbcPipelineStore(new JdbcTemplate(dataSource), DatabaseVendor.SQLITE, transactions);
            PipelineDefinition definition = definition();
            store.createDefinition(definition);
            PipelineRun run = store.createRun(
                            definition,
                            new PipelineRun(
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
                                    AT,
                                    AT))
                    .run();
            PipelineStageRun stage = stage(run);
            store.createStage(stage, run.fencingToken());

            for (int batch = 0; batch < 100; batch++) {
                int first = batch * 1000 + 1;
                int last = (batch + 1) * 1000;
                StringBuilder content = new StringBuilder();
                for (int seq = first; seq <= last; seq++) {
                    content.append("{\"seq\":").append(seq).append(",\"stream\":\"STDOUT\",\"text\":\"line\"}\n");
                }
                String chunk = content.toString();
                unitOfWork.run(() -> store.appendLog(
                        TENANT.value(),
                        run.id(),
                        stage.id(),
                        run.fencingToken(),
                        first,
                        last,
                        chunk,
                        chunk.getBytes(StandardCharsets.UTF_8).length,
                        AT));
            }

            assertEquals(
                    100_001,
                    store.findStage(TENANT.value(), stage.id()).orElseThrow().logCursor());
            List<PipelineStageLogChunk> tail = store.logs(TENANT.value(), stage.id(), 1, 99_001, 10);
            assertEquals(1, tail.size());
            assertEquals(99_001, tail.getFirst().seqStart());
            assertEquals(100_000, tail.getFirst().seqEnd());
        }
    }

    private static PipelineDefinition definition() {
        UUID definitionId = UUID.randomUUID();
        PipelineStageConfig config = PipelineStageConfig.build(UUID.randomUUID());
        PipelineStageDefinition stage = new PipelineStageDefinition(
                UUID.randomUUID(),
                TENANT.value(),
                definitionId,
                "build",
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
        return new PipelineDefinition(
                definitionId, TENANT.value(), "logs", "", true, 1, 1, "owner", AT, "owner", AT, null, List.of(stage));
    }

    private static PipelineStageRun stage(PipelineRun run) {
        return new PipelineStageRun(
                UUID.randomUUID(),
                TENANT.value(),
                run.id(),
                null,
                "build",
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
                null,
                null,
                AT,
                AT);
    }
}
