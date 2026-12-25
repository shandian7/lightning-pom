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

import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineChainEvent;
import com.lightningpom.pipeline.core.pipeline.PipelineChainTrigger;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Row mapping and event-claim copies for {@link JdbcPipelineChainStore}. */
final class JdbcChainRows {

    static final ObjectMapper MAPPER = new ObjectMapper();

    private JdbcChainRows() {}

    static PipelineChainEvent claimed(PipelineChainEvent event, String token, Instant claimExpiresAt, Instant now) {
        return new PipelineChainEvent(
                event.tenantId(),
                event.id(),
                event.chainTriggerId(),
                event.upstreamDefinitionId(),
                event.downstreamDefinitionId(),
                event.upstreamRunId(),
                event.upstreamStatus(),
                event.onStatus(),
                PipelineChainEvent.State.CLAIMED,
                event.reason(),
                event.downstreamRunId(),
                event.attempts() + 1,
                event.nextAttemptAt(),
                token,
                claimExpiresAt,
                event.createdAt(),
                now);
    }

    static PipelineChainTrigger mapChain(ResultSet row) throws SQLException {
        return new PipelineChainTrigger(
                UUID.fromString(row.getString("id")),
                UUID.fromString(row.getString("tenant_id")),
                UUID.fromString(row.getString("upstream_definition_id")),
                UUID.fromString(row.getString("downstream_definition_id")),
                integer(row, "downstream_definition_version"),
                mapping(row.getString("parameter_mapping_json")),
                PipelineChainTrigger.OnStatus.valueOf(row.getString("on_status")),
                row.getString("when_expression"),
                PipelineChainTrigger.OnBusy.valueOf(row.getString("on_busy")),
                row.getInt("queue_ttl_seconds"),
                uuid(row, "grant_id"),
                row.getBoolean("enabled"),
                row.getString("created_by"),
                Instant.ofEpochMilli(row.getLong("created_at_epoch_millis")),
                row.getString("updated_by"),
                Instant.ofEpochMilli(row.getLong("updated_at_epoch_millis")),
                instant(row, "deleted_at_epoch_millis"));
    }

    static PipelineChainEvent mapEvent(ResultSet row) throws SQLException {
        return new PipelineChainEvent(
                UUID.fromString(row.getString("tenant_id")),
                UUID.fromString(row.getString("id")),
                UUID.fromString(row.getString("chain_trigger_id")),
                UUID.fromString(row.getString("upstream_definition_id")),
                UUID.fromString(row.getString("downstream_definition_id")),
                UUID.fromString(row.getString("upstream_run_id")),
                PipelineRunStatus.valueOf(row.getString("upstream_status")),
                PipelineChainTrigger.OnStatus.valueOf(row.getString("on_status")),
                PipelineChainEvent.State.valueOf(row.getString("state")),
                row.getString("reason"),
                uuid(row, "downstream_run_id"),
                row.getInt("attempts"),
                instant(row, "next_attempt_at_epoch_millis"),
                row.getString("claim_token"),
                instant(row, "claim_expires_at_epoch_millis"),
                Instant.ofEpochMilli(row.getLong("created_at_epoch_millis")),
                Instant.ofEpochMilli(row.getLong("updated_at_epoch_millis")));
    }

    static Map<String, String> mapping(String json) {
        try {
            JsonNode node = JdbcChainRows.MAPPER.readTree(json);
            Map<String, String> values = new LinkedHashMap<>();
            node.properties()
                    .forEach(
                            entry -> values.put(entry.getKey(), entry.getValue().asString()));
            return Map.copyOf(values);
        } catch (JacksonException | IllegalArgumentException invalid) {
            throw new IllegalStateException("stored pipeline chain mapping is invalid", invalid);
        }
    }

    static UUID uuid(ResultSet row, String column) throws SQLException {
        String value = row.getString(column);
        return value == null ? null : UUID.fromString(value);
    }

    static Integer integer(ResultSet row, String column) throws SQLException {
        int value = row.getInt(column);
        return row.wasNull() ? null : value;
    }

    static Instant instant(ResultSet row, String column) throws SQLException {
        long value = row.getLong(column);
        return row.wasNull() ? null : Instant.ofEpochMilli(value);
    }

    static Long instant(Instant value) {
        return value == null ? null : value.toEpochMilli();
    }

    static List<PipelineChainEvent> claimMySql(
            JdbcTemplate jdbc,
            RowMapper<PipelineChainEvent> eventMapper,
            Instant now,
            Instant claimExpiresAt,
            int limit) {
        List<PipelineChainEvent> due =
                jdbc.query(JdbcChainSql.CLAIM_DUE_MYSQL, eventMapper, now.toEpochMilli(), now.toEpochMilli(), limit);
        List<PipelineChainEvent> claimed = new ArrayList<>(due.size());
        for (PipelineChainEvent event : due) {
            String token = UUID.randomUUID().toString();
            if (jdbc.update(
                            JdbcChainSql.CLAIM_EVENT,
                            token,
                            claimExpiresAt.toEpochMilli(),
                            now.toEpochMilli(),
                            event.tenantId().toString(),
                            event.id().toString(),
                            now.toEpochMilli(),
                            now.toEpochMilli())
                    == 1) {
                claimed.add(claimed(event, token, claimExpiresAt, now));
            }
        }
        return List.copyOf(claimed);
    }

    static boolean lockDownstream(JdbcTemplate jdbc, DatabaseVendor vendor, UUID tenantId, UUID definitionId) {
        String sql = vendor == DatabaseVendor.SQLITE
                ? JdbcChainSql.LOCK_DOWNSTREAM_SQLITE
                : JdbcChainSql.LOCK_DOWNSTREAM_MYSQL;
        return !jdbc.queryForList(sql, String.class, tenantId.toString(), definitionId.toString())
                .isEmpty();
    }
}
