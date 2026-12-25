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

import com.lightningpom.pipeline.core.pipeline.PipelineConcurrencyPolicy;
import com.lightningpom.pipeline.core.pipeline.PipelineQueueItem;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;

/** Row mapping for queue items and concurrency policies read by {@link JdbcPipelineAdmissionStore}. */
final class JdbcPipelineAdmissionRows {

    private JdbcPipelineAdmissionRows() {}

    static PipelineQueueItem queue(ResultSet row) throws SQLException {
        return new PipelineQueueItem(
                UUID.fromString(row.getString("id")),
                UUID.fromString(row.getString("tenant_id")),
                PipelineQueueItem.SubjectType.valueOf(row.getString("subject_type")),
                UUID.fromString(row.getString("subject_id")),
                UUID.fromString(row.getString("run_id")),
                uuid(row, "stage_run_id"),
                row.getString("concurrency_key"),
                row.getInt("priority"),
                PipelineQueueItem.State.valueOf(row.getString("state")),
                Instant.ofEpochMilli(row.getLong("queued_at_epoch_millis")),
                Instant.ofEpochMilli(row.getLong("expires_at_epoch_millis")),
                row.getString("claim_token"),
                instant(row, "claim_expires_at_epoch_millis"),
                Instant.ofEpochMilli(row.getLong("created_at_epoch_millis")),
                Instant.ofEpochMilli(row.getLong("updated_at_epoch_millis")));
    }

    static PipelineConcurrencyPolicy policy(ResultSet row) throws SQLException {
        return new PipelineConcurrencyPolicy(
                UUID.fromString(row.getString("tenant_id")),
                PipelineConcurrencyPolicy.Scope.valueOf(row.getString("scope")),
                row.getString("scope_key"),
                row.getInt("max_active_runs"),
                row.getInt("max_active_stages"),
                row.getInt("weight"),
                row.getLong("version"),
                row.getString("updated_by"),
                Instant.ofEpochMilli(row.getLong("updated_at_epoch_millis")));
    }

    static UUID uuid(ResultSet row, String column) throws SQLException {
        String value = row.getString(column);
        return value == null ? null : UUID.fromString(value);
    }

    static Instant instant(ResultSet row, String column) throws SQLException {
        long value = row.getLong(column);
        return row.wasNull() ? null : Instant.ofEpochMilli(value);
    }
}
