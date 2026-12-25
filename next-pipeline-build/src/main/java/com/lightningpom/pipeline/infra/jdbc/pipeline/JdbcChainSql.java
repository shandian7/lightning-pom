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

/** SQL statements used by {@link JdbcPipelineChainStore}. */
final class JdbcChainSql {

    private JdbcChainSql() {}

    static final String CHAIN_COLUMNS =
            "tenant_id, id, upstream_definition_id, downstream_definition_id, downstream_definition_version,"
                    + " parameter_mapping_json, on_status, when_expression, on_busy, queue_ttl_seconds, grant_id,"
                    + " enabled, created_by, created_at_epoch_millis, updated_by, updated_at_epoch_millis,"
                    + " deleted_at_epoch_millis";
    static final String EVENT_COLUMNS =
            "tenant_id, id, chain_trigger_id, upstream_definition_id, downstream_definition_id, upstream_run_id,"
                    + " upstream_status, on_status, state, reason, downstream_run_id, attempts,"
                    + " next_attempt_at_epoch_millis, claim_token, claim_expires_at_epoch_millis,"
                    + " created_at_epoch_millis, updated_at_epoch_millis";
    static final String SELECT_CHAIN = "SELECT " + CHAIN_COLUMNS
            + " FROM pipeline_chain_trigger WHERE tenant_id = ? AND id = ? AND deleted_at_epoch_millis IS NULL";
    static final String SELECT_EDGE = "SELECT " + CHAIN_COLUMNS
            + " FROM pipeline_chain_trigger WHERE tenant_id = ? AND upstream_definition_id = ?"
            + " AND downstream_definition_id = ? AND on_status = ?";
    static final String SELECT_CHAINS = "SELECT " + CHAIN_COLUMNS
            + " FROM pipeline_chain_trigger WHERE tenant_id = ?"
            + " AND (upstream_definition_id = ? OR downstream_definition_id = ?)"
            + " AND deleted_at_epoch_millis IS NULL ORDER BY created_at_epoch_millis, id";
    static final String SELECT_GRAPH = "SELECT " + CHAIN_COLUMNS
            + " FROM pipeline_chain_trigger WHERE tenant_id = ? AND deleted_at_epoch_millis IS NULL ORDER BY id";
    static final String SELECT_ENABLED = "SELECT " + CHAIN_COLUMNS
            + " FROM pipeline_chain_trigger WHERE tenant_id = ? AND upstream_definition_id = ?"
            + " AND enabled = TRUE AND deleted_at_epoch_millis IS NULL ORDER BY id";
    static final String INSERT_CHAIN = "INSERT INTO pipeline_chain_trigger (" + CHAIN_COLUMNS
            + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
    static final String RESTORE_CHAIN = "UPDATE pipeline_chain_trigger SET downstream_definition_id = ?,"
            + " downstream_definition_version = ?, parameter_mapping_json = ?, on_status = ?, when_expression = ?,"
            + " on_busy = ?, queue_ttl_seconds = ?, grant_id = ?, enabled = ?, updated_by = ?,"
            + " updated_at_epoch_millis = ?, deleted_at_epoch_millis = NULL"
            + " WHERE tenant_id = ? AND id = ? AND deleted_at_epoch_millis IS NOT NULL";
    static final String UPDATE_CHAIN = "UPDATE pipeline_chain_trigger SET downstream_definition_id = ?,"
            + " downstream_definition_version = ?, parameter_mapping_json = ?, on_status = ?, when_expression = ?,"
            + " on_busy = ?, queue_ttl_seconds = ?, grant_id = ?, enabled = ?, updated_by = ?,"
            + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ?"
            + " AND deleted_at_epoch_millis IS NULL";
    static final String DELETE_CHAIN = "UPDATE pipeline_chain_trigger SET enabled = FALSE,"
            + " deleted_at_epoch_millis = ?, updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ?"
            + " AND deleted_at_epoch_millis IS NULL";
    static final String SELECT_TERMINAL_RUNS = "SELECT " + JdbcPipelineRows.RUN_COLUMNS
            + " FROM pipeline_run WHERE chain_enqueued_at_epoch_millis IS NULL"
            + " AND status IN ('SUCCEEDED','FAILED','PARTIAL','ABNORMAL','CANCELLED')"
            + " AND ended_at_epoch_millis <= ?";
    static final String TERMINAL_RUN_KEYSET =
            " AND (ended_at_epoch_millis > ? OR (ended_at_epoch_millis = ? AND id > ?))";
    static final String MARK_CHAIN_ENQUEUED = "UPDATE pipeline_run SET chain_enqueued_at_epoch_millis = ?,"
            + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ?"
            + " AND chain_enqueued_at_epoch_millis IS NULL"
            + " AND status IN ('SUCCEEDED','FAILED','PARTIAL','ABNORMAL','CANCELLED')";
    static final String SELECT_EVENTS = "SELECT " + EVENT_COLUMNS
            + " FROM pipeline_chain_event WHERE tenant_id = ? AND upstream_run_id = ?"
            + " ORDER BY created_at_epoch_millis DESC, id DESC LIMIT ? OFFSET ?";
    static final String COUNT_EVENTS =
            "SELECT COUNT(*) FROM pipeline_chain_event" + " WHERE tenant_id = ? AND upstream_run_id = ?";
    static final String SELECT_CHAIN_EVENTS = "SELECT " + EVENT_COLUMNS
            + " FROM pipeline_chain_event WHERE tenant_id = ? AND chain_trigger_id = ?"
            + " ORDER BY created_at_epoch_millis DESC, id DESC LIMIT ? OFFSET ?";
    static final String COUNT_CHAIN_EVENTS =
            "SELECT COUNT(*) FROM pipeline_chain_event WHERE tenant_id = ? AND chain_trigger_id = ?";
    static final String SELECT_DUE_EVENTS = "SELECT " + EVENT_COLUMNS
            + " FROM pipeline_chain_event WHERE (state = 'PENDING' OR (state = 'CLAIMED'"
            + " AND claim_expires_at_epoch_millis <= ?))"
            + " AND (next_attempt_at_epoch_millis IS NULL OR next_attempt_at_epoch_millis <= ?)"
            + " ORDER BY created_at_epoch_millis, id LIMIT ?";
    static final String CLAIM_DUE_MYSQL = SELECT_DUE_EVENTS + " FOR UPDATE SKIP LOCKED";
    static final String INSERT_EVENT = "INSERT INTO pipeline_chain_event (" + EVENT_COLUMNS
            + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
    static final String CLAIM_EVENT = "UPDATE pipeline_chain_event SET state = 'CLAIMED', attempts = attempts + 1,"
            + " claim_token = ?, claim_expires_at_epoch_millis = ?, updated_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND id = ? AND (state = 'PENDING' OR (state = 'CLAIMED'"
            + " AND claim_expires_at_epoch_millis <= ?))"
            + " AND (next_attempt_at_epoch_millis IS NULL OR next_attempt_at_epoch_millis <= ?)";
    static final String DEFER_EVENT = "UPDATE pipeline_chain_event SET state = 'PENDING', claim_token = NULL,"
            + " claim_expires_at_epoch_millis = NULL, next_attempt_at_epoch_millis = ?, updated_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND id = ? AND state = 'CLAIMED' AND claim_token = ?";
    static final String RETRY_EVENT = "UPDATE pipeline_chain_event SET state = 'PENDING', attempts = ?,"
            + " next_attempt_at_epoch_millis = ?, claim_token = NULL, claim_expires_at_epoch_millis = NULL,"
            + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ?"
            + " AND state = 'CLAIMED' AND claim_token = ?";
    static final String START_EVENT = "UPDATE pipeline_chain_event SET state = 'STARTED', downstream_run_id = ?,"
            + " claim_token = NULL, claim_expires_at_epoch_millis = NULL, updated_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND id = ? AND state = 'CLAIMED' AND claim_token = ?";
    static final String SKIP_EVENT = "UPDATE pipeline_chain_event SET state = 'SKIPPED', reason = ?,"
            + " claim_token = NULL, claim_expires_at_epoch_millis = NULL, updated_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND id = ? AND state = 'CLAIMED' AND claim_token = ?";
    static final String FAIL_EVENT = "UPDATE pipeline_chain_event SET state = 'FAILED', reason = ?,"
            + " claim_token = NULL, claim_expires_at_epoch_millis = NULL, updated_at_epoch_millis = ?"
            + " WHERE tenant_id = ? AND id = ? AND state = 'CLAIMED' AND claim_token = ?";
    static final String QUEUED_RUN_COUNT = "SELECT COUNT(*) FROM pipeline_run WHERE tenant_id = ?"
            + " AND definition_id = ? AND status = 'QUEUED' AND queue_state = 'WAITING'";
    static final String QUEUED_EVENT_COUNT = "SELECT COUNT(*) FROM pipeline_chain_event WHERE tenant_id = ?"
            + " AND downstream_definition_id = ? AND state IN ('PENDING','CLAIMED')";
    static final String LOCK_DOWNSTREAM_MYSQL = "SELECT id FROM pipeline_definition"
            + " WHERE tenant_id = ? AND id = ? AND deleted_at_epoch_millis IS NULL FOR UPDATE";
    static final String LOCK_DOWNSTREAM_SQLITE = "SELECT id FROM pipeline_definition"
            + " WHERE tenant_id = ? AND id = ? AND deleted_at_epoch_millis IS NULL";
    static final String DELETE_EVENTS = "DELETE FROM pipeline_chain_event WHERE created_at_epoch_millis < ?"
            + " AND state IN ('STARTED','SKIPPED','FAILED','EXPIRED')";
}
