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

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.failure.Failures;
import com.lightningpom.observability.core.observation.AgentMetricKind;
import com.lightningpom.observability.core.observation.MetricPoint;
import com.lightningpom.observability.core.port.MetricHistoryStore;
import com.lightningpom.platform.infra.jdbc.ConstraintViolations;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.protocol.NodeMetrics;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Raw samples and their 5-minute rollups in the raw and rollup tables, plus the daily cleanup lease.
 *
 * <p>The raw unique index over (tenant_id, agent_id, sampled_at) is the idempotency rule. A reconnect can make
 * the same sample arrive twice; the second insert is answered by the index rather than by a read before it, and
 * the rollup is not touched. When the raw insert succeeds, the seven rollup rows are upserted in the same
 * transaction: a chart whose raw point exists but whose bucket missed it would be a history with a hole nobody
 * could explain.
 *
 * <p>The cleanup lease is a one-row conditional update, the same shape build_schedule uses for its cron. The
 * last completed cleanup is stamped only by the owner that still holds the lease, so an owner whose lease
 * expired and was taken over cannot mark the next instance's work as done.
 */
public class JdbcMetricHistoryStore implements MetricHistoryStore {

    private static final String INSERT_SAMPLE =
            "INSERT INTO agent_metric_sample (tenant_id, id, agent_id, sampled_at_epoch_millis, cpu_percent,"
                    + " load1, load5, load15, memory_total_bytes, memory_used_bytes, disk_total_bytes,"
                    + " disk_used_bytes, process_count) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    private static final String ROLLUP_COLUMNS = "tenant_id, agent_id, bucket_start_epoch_millis, metric,"
            + " avg_value, max_value, min_value, sample_count";

    private static final String UPSERT_ROLLUP_MYSQL = "INSERT INTO agent_metric_rollup (" + ROLLUP_COLUMNS
            + ") VALUES (?, ?, ?, ?, ?, ?, ?, 1) ON DUPLICATE KEY UPDATE"
            + " avg_value = (avg_value * sample_count + VALUES(avg_value)) / (sample_count + 1),"
            + " max_value = GREATEST(max_value, VALUES(max_value)),"
            + " min_value = LEAST(min_value, VALUES(min_value)),"
            + " sample_count = sample_count + 1";

    private static final String UPSERT_ROLLUP_SQLITE = "INSERT INTO agent_metric_rollup (" + ROLLUP_COLUMNS
            + ") VALUES (?, ?, ?, ?, ?, ?, ?, 1) ON CONFLICT(tenant_id, agent_id, bucket_start_epoch_millis, metric)"
            + " DO UPDATE SET"
            + " avg_value = (avg_value * sample_count + excluded.avg_value) / (sample_count + 1),"
            + " max_value = MAX(max_value, excluded.max_value),"
            + " min_value = MIN(min_value, excluded.min_value),"
            + " sample_count = sample_count + 1";

    private static final String UPSERT_ROLLUP_POSTGRESQL = "INSERT INTO agent_metric_rollup (" + ROLLUP_COLUMNS
            + ") VALUES (?, ?, ?, ?, ?, ?, ?, 1)"
            + " ON CONFLICT(tenant_id, agent_id, bucket_start_epoch_millis, metric) DO UPDATE SET"
            + " avg_value = (agent_metric_rollup.avg_value * sample_count + excluded.avg_value) / (sample_count + 1),"
            + " max_value = GREATEST(agent_metric_rollup.max_value, excluded.max_value),"
            + " min_value = LEAST(agent_metric_rollup.min_value, excluded.min_value),"
            + " sample_count = sample_count + 1";

    private static final String SELECT_SAMPLES = "SELECT sampled_at_epoch_millis, cpu_percent, load1, load5,"
            + " load15, memory_total_bytes, memory_used_bytes, disk_total_bytes, disk_used_bytes, process_count"
            + " FROM agent_metric_sample WHERE tenant_id = ? AND agent_id = ?"
            + " AND sampled_at_epoch_millis >= ? AND sampled_at_epoch_millis <= ?"
            + " ORDER BY sampled_at_epoch_millis LIMIT ?";

    private static final String SELECT_ROLLUPS = "SELECT bucket_start_epoch_millis, metric, avg_value,"
            + " max_value, min_value, sample_count FROM agent_metric_rollup"
            + " WHERE tenant_id = ? AND agent_id = ? AND bucket_start_epoch_millis >= ?"
            + " AND bucket_start_epoch_millis <= ?"
            + " ORDER BY bucket_start_epoch_millis, metric LIMIT ?";

    private static final String CLAIM_CLEANUP = "UPDATE agent_metric_cleanup SET lease_owner = ?,"
            + " leased_until_epoch_millis = ? WHERE id = 'metrics'"
            + " AND (leased_until_epoch_millis IS NULL OR leased_until_epoch_millis < ?)"
            + " AND (last_cleaned_at_epoch_millis IS NULL OR last_cleaned_at_epoch_millis < ?)";

    private static final String DELETE_RAW = "DELETE FROM agent_metric_sample WHERE sampled_at_epoch_millis < ?";

    private static final String DELETE_ROLLUP = "DELETE FROM agent_metric_rollup WHERE bucket_start_epoch_millis < ?";

    private static final String FINISH_CLEANUP = "UPDATE agent_metric_cleanup SET last_cleaned_at_epoch_millis = ?,"
            + " lease_owner = NULL, leased_until_epoch_millis = NULL"
            + " WHERE id = 'metrics' AND lease_owner = ?";

    private static final long BUCKET_MILLIS = 300_000L;

    private final JdbcTemplate jdbc;
    private final DatabaseVendor vendor;
    private final TransactionTemplate transactions;

    public JdbcMetricHistoryStore(JdbcTemplate jdbc, DatabaseVendor vendor, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.vendor = vendor;
        this.transactions = transactions;
    }

    @Override
    public void appendSample(TenantId tenant, AgentId agent, NodeMetrics sample) {
        List<RollupValue> rollups = rollupsOf(sample);
        transactions.executeWithoutResult(status -> {
            try {
                jdbc.update(
                        INSERT_SAMPLE,
                        tenant.toString(),
                        UUID.randomUUID().toString(),
                        agent.toString(),
                        sample.sampledAt().toEpochMilli(),
                        sample.cpuPercent(),
                        sample.load1(),
                        sample.load5(),
                        sample.load15(),
                        sample.memoryTotalBytes(),
                        sample.memoryUsedBytes(),
                        sample.diskTotalBytes(),
                        sample.diskUsedBytes(),
                        sample.processCount());
            } catch (RuntimeException failure) {
                if (ConstraintViolations.isUniqueViolationOnMetricSampleTime(failure)) {
                    // The same instant is the same fact; a reconnect must not turn one sample into an error or
                    // fold it into the rollup a second time. The transaction has nothing to undo.
                    return;
                }
                Failures.rethrow(failure);
                return;
            }
            long bucket = bucketStart(sample.sampledAt());
            // PostgreSQL's pair functions are GREATEST/LEAST like MySQL's; SQLite only has the
            // two-argument MAX/MIN, hence the third spelling.
            String sql = switch (vendor) {
                case MYSQL -> UPSERT_ROLLUP_MYSQL;
                case POSTGRESQL -> UPSERT_ROLLUP_POSTGRESQL;
                case SQLITE -> UPSERT_ROLLUP_SQLITE;
            };
            for (RollupValue rollup : rollups) {
                jdbc.update(
                        sql,
                        tenant.toString(),
                        agent.toString(),
                        bucket,
                        rollup.kind().name(),
                        rollup.value(),
                        rollup.value(),
                        rollup.value());
            }
        });
    }

    @Override
    public List<MetricPoint> samples(TenantId tenant, AgentId agent, Instant from, Instant to, int limit) {
        return jdbc.query(
                SELECT_SAMPLES,
                (rs, row) -> {
                    List<MetricPoint.MetricValue> values = new ArrayList<>(7);
                    values.add(value(AgentMetricKind.CPU, rs.getDouble("cpu_percent")));
                    values.add(value(AgentMetricKind.LOAD1, rs.getDouble("load1")));
                    values.add(value(AgentMetricKind.LOAD5, rs.getDouble("load5")));
                    values.add(value(AgentMetricKind.LOAD15, rs.getDouble("load15")));
                    long memoryTotal = rs.getLong("memory_total_bytes");
                    if (memoryTotal > 0) {
                        values.add(
                                value(AgentMetricKind.MEMORY, 100.0 * rs.getLong("memory_used_bytes") / memoryTotal));
                    }
                    long diskTotal = rs.getLong("disk_total_bytes");
                    if (diskTotal > 0) {
                        values.add(value(AgentMetricKind.DISK, 100.0 * rs.getLong("disk_used_bytes") / diskTotal));
                    }
                    values.add(value(AgentMetricKind.PROCESS_COUNT, rs.getInt("process_count")));
                    return new MetricPoint(rs.getLong("sampled_at_epoch_millis"), values);
                },
                tenant.toString(),
                agent.toString(),
                from.toEpochMilli(),
                to.toEpochMilli(),
                limit);
    }

    @Override
    public List<MetricPoint> rollups(TenantId tenant, AgentId agent, Instant from, Instant to, int limit) {
        Map<Long, List<MetricPoint.MetricValue>> buckets = new LinkedHashMap<>();
        jdbc.query(
                SELECT_ROLLUPS,
                rs -> {
                    long bucket = rs.getLong("bucket_start_epoch_millis");
                    buckets.computeIfAbsent(bucket, _ -> new ArrayList<>(7))
                            .add(new MetricPoint.MetricValue(
                                    AgentMetricKind.valueOf(rs.getString("metric")),
                                    rs.getDouble("avg_value"),
                                    rs.getDouble("max_value"),
                                    rs.getDouble("min_value"),
                                    rs.getInt("sample_count")));
                },
                tenant.toString(),
                agent.toString(),
                from.toEpochMilli(),
                to.toEpochMilli(),
                rollupRowLimit(limit));
        List<MetricPoint> points = new ArrayList<>(buckets.size());
        for (Map.Entry<Long, List<MetricPoint.MetricValue>> entry : buckets.entrySet()) {
            entry.getValue()
                    .sort(Comparator.comparingInt(value -> value.metric().ordinal()));
            points.add(new MetricPoint(entry.getKey(), entry.getValue()));
        }
        return points;
    }

    @Override
    public boolean claimCleanup(String owner, Instant now, Instant leaseUntil, Instant dueBefore) {
        return jdbc.update(
                        CLAIM_CLEANUP, owner, leaseUntil.toEpochMilli(), now.toEpochMilli(), dueBefore.toEpochMilli())
                > 0;
    }

    @Override
    public int deleteRawBefore(Instant cutoff) {
        return jdbc.update(DELETE_RAW, cutoff.toEpochMilli());
    }

    @Override
    public int deleteRollupBefore(Instant cutoff) {
        return jdbc.update(DELETE_ROLLUP, cutoff.toEpochMilli());
    }

    @Override
    public boolean finishCleanup(String owner, Instant finishedAt) {
        return jdbc.update(FINISH_CLEANUP, finishedAt.toEpochMilli(), owner) > 0;
    }

    private static MetricPoint.MetricValue value(AgentMetricKind kind, double number) {
        return new MetricPoint.MetricValue(kind, number, number, number, 1);
    }

    /**
     * One bucket can contribute seven rows. A caller asks for at most {@code limit} points and uses one extra
     * to detect overflow; multiply by the metric count so the query can produce that extra bucket without
     * being cut in the middle of its rows.
     */
    private static int rollupRowLimit(int limit) {
        return Math.multiplyExact(limit, AgentMetricKind.values().length);
    }

    private static long bucketStart(Instant sampledAt) {
        return Math.floorDiv(sampledAt.toEpochMilli(), BUCKET_MILLIS) * BUCKET_MILLIS;
    }

    /**
     * The seven rollup values one sample contributes.
     *
     * <p>Memory and disk are stored as percentages, the same number the live gauges publish; a host that
     * reports no total (0) contributes no bucket row for that metric instead of a fabricated zero. CPU 0 and
     * process count 0 are real answers and are kept.
     */
    private static List<RollupValue> rollupsOf(NodeMetrics sample) {
        List<RollupValue> values = new ArrayList<>(AgentMetricKind.values().length);
        values.add(new RollupValue(AgentMetricKind.CPU, sample.cpuPercent()));
        values.add(new RollupValue(AgentMetricKind.LOAD1, sample.load1()));
        values.add(new RollupValue(AgentMetricKind.LOAD5, sample.load5()));
        values.add(new RollupValue(AgentMetricKind.LOAD15, sample.load15()));
        if (sample.memoryTotalBytes() > 0) {
            values.add(new RollupValue(
                    AgentMetricKind.MEMORY, 100.0 * sample.memoryUsedBytes() / sample.memoryTotalBytes()));
        }
        if (sample.diskTotalBytes() > 0) {
            values.add(new RollupValue(AgentMetricKind.DISK, 100.0 * sample.diskUsedBytes() / sample.diskTotalBytes()));
        }
        values.add(new RollupValue(AgentMetricKind.PROCESS_COUNT, sample.processCount()));
        return values;
    }

    private record RollupValue(AgentMetricKind kind, double value) {}
}
