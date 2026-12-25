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
package com.lightningpom.observability.infra.jdbc.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.observability.core.observation.AgentMetricKind;
import com.lightningpom.observability.core.observation.MetricPoint;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.lightningpom.protocol.NodeMetrics;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** The raw sample append and the two schema rules that make it trustworthy. */
class JdbcMetricHistoryStoreTest {

    private static final Instant AT = Instant.parse("2026-11-17T09:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final AgentId AGENT = AgentId.random();

    @Test
    void aSampleLandsWithEveryFieldTheChartNeeds(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("metrics.db"))) {
            JdbcMetricHistoryStore store = store(fixture);

            store.appendSample(TENANT, AGENT, sample(AT, 12.5));

            Map<String, Object> row = fixture.jdbc()
                    .queryForMap(
                            "SELECT * FROM agent_metric_sample WHERE tenant_id = ? AND agent_id = ?",
                            TENANT.toString(),
                            AGENT.toString());
            assertEquals(AT.toEpochMilli(), ((Number) row.get("sampled_at_epoch_millis")).longValue());
            assertEquals(12.5, ((Number) row.get("cpu_percent")).doubleValue());
            assertEquals(1.5, ((Number) row.get("load1")).doubleValue());
            assertEquals(1024L, ((Number) row.get("memory_total_bytes")).longValue());
            assertEquals(512L, ((Number) row.get("memory_used_bytes")).longValue());
            assertEquals(7, ((Number) row.get("process_count")).intValue());
        }
    }

    /** The unique index is the idempotency rule: a reconnect's duplicate is one fact, not two rows. */
    @Test
    void aDuplicateSampleAtTheSameInstantIsDropped(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("metrics.db"))) {
            JdbcMetricHistoryStore store = store(fixture);

            store.appendSample(TENANT, AGENT, sample(AT, 12.5));
            store.appendSample(TENANT, AGENT, sample(AT, 12.5));

            Integer rows = fixture.jdbc().queryForObject("SELECT COUNT(*) FROM agent_metric_sample", Integer.class);
            assertEquals(1, rows, "the unique index over (tenant, agent, sampled_at) keeps one copy");
        }
    }

    @Test
    void theRollupTableOnlyAcceptsTheSevenNamedMetrics(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("metrics.db"))) {
            assertThrows(
                    DataAccessException.class,
                    () -> fixture.jdbc()
                            .update(
                                    "INSERT INTO agent_metric_rollup (tenant_id, agent_id,"
                                            + " bucket_start_epoch_millis, metric, avg_value, max_value, min_value,"
                                            + " sample_count) VALUES (?, ?, 0, 'UPLOAD', 1, 1, 1, 1)",
                                    TENANT.toString(),
                                    AGENT.toString()),
                    "V89's CHECK names AgentMetricKind; a metric outside it is a row the chart cannot label");
        }
    }

    @Test
    void aSecondSampleInTheSameBucketIsAveragedAndBounded(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("metrics.db"))) {
            JdbcMetricHistoryStore store = store(fixture);
            store.appendSample(TENANT, AGENT, sample(AT, 10));
            store.appendSample(TENANT, AGENT, sample(AT.plusSeconds(30), 20));

            Map<String, Object> cpu = fixture.jdbc()
                    .queryForMap("SELECT avg_value, max_value, min_value, sample_count FROM agent_metric_rollup"
                            + " WHERE metric = 'CPU'");
            assertEquals(15.0, ((Number) cpu.get("avg_value")).doubleValue(), 0.0001);
            assertEquals(20.0, ((Number) cpu.get("max_value")).doubleValue(), 0.0001);
            assertEquals(10.0, ((Number) cpu.get("min_value")).doubleValue(), 0.0001);
            assertEquals(2, ((Number) cpu.get("sample_count")).intValue());

            Map<String, Object> memory =
                    fixture.jdbc().queryForMap("SELECT avg_value FROM agent_metric_rollup WHERE metric = 'MEMORY'");
            assertEquals(
                    50.0,
                    ((Number) memory.get("avg_value")).doubleValue(),
                    0.0001,
                    "memory is the same percentage the live gauge publishes");
        }
    }

    @Test
    void rawAndRollupReadsReturnPointsInsideTheWindow(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("metrics.db"))) {
            JdbcMetricHistoryStore store = store(fixture);
            store.appendSample(TENANT, AGENT, sample(AT, 10));
            store.appendSample(TENANT, AGENT, sample(AT.plusSeconds(30), 20));

            List<MetricPoint> raw = store.samples(TENANT, AGENT, AT.minusSeconds(1), AT.plusSeconds(60), 10);
            assertEquals(2, raw.size());
            assertEquals(
                    10.0,
                    raw.getFirst().metrics().stream()
                            .filter(value -> value.metric() == AgentMetricKind.CPU)
                            .findFirst()
                            .orElseThrow()
                            .avg());

            List<MetricPoint> rollups = store.rollups(TENANT, AGENT, AT.minusSeconds(1), AT.plusSeconds(60), 10);
            assertEquals(1, rollups.size(), "both samples are in one five-minute bucket");
            assertEquals(
                    2,
                    rollups.getFirst().metrics().stream()
                            .filter(value -> value.metric() == AgentMetricKind.CPU)
                            .findFirst()
                            .orElseThrow()
                            .sampleCount());
        }
    }

    @Test
    void theDailyLeaseIsOneOwnerAndTheWindowsDeleteWhatTheyName(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("metrics.db"))) {
            JdbcMetricHistoryStore store = store(fixture);
            Instant now = AT.plusSeconds(1_000_000);
            store.appendSample(TENANT, AGENT, sample(now.minusSeconds(25 * 3600), 10));
            store.appendSample(TENANT, AGENT, sample(now, 10));

            assertTrue(store.claimCleanup("owner-1", now, now.plusSeconds(600), now.minusSeconds(24 * 3600)));
            assertFalse(
                    store.claimCleanup("owner-2", now, now.plusSeconds(600), now.minusSeconds(24 * 3600)),
                    "an unexpired lease is not taken over");

            assertEquals(1, store.deleteRawBefore(now.minusSeconds(24 * 3600)), "only the 25-hour sample goes");
            assertEquals(0, store.deleteRollupBefore(now.minusSeconds(7 * 86400)), "both buckets are inside 7 days");
            assertTrue(store.finishCleanup("owner-1", now));
            assertFalse(
                    store.claimCleanup(
                            "owner-3", now.plusSeconds(1), now.plusSeconds(601), now.minusSeconds(24 * 3600)),
                    "the completed cleanup is not due again within the same day");
        }
    }

    private static JdbcMetricHistoryStore store(SqliteFixture fixture) {
        return new JdbcMetricHistoryStore(
                fixture.jdbc(),
                DatabaseVendor.SQLITE,
                new TransactionTemplate(new DataSourceTransactionManager(fixture.dataSource())));
    }

    private static NodeMetrics sample(Instant at, double cpu) {
        return new NodeMetrics(at, cpu, 1.5, 1.0, 0.5, 1024L, 512L, 2048L, 1024L, 7);
    }
}
