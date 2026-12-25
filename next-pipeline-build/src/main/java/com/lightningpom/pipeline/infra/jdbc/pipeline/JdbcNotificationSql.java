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

/** SQL statements for the notification delivery queue, shared by the artifact/notification store. */
final class JdbcNotificationSql {

    private JdbcNotificationSql() {}

    static final String NOTIFICATION_COLUMNS =
            "tenant_id, id, stage_run_id, channel_id, send_started_at_epoch_millis, status, attempts,"
                    + " next_attempt_at_epoch_millis, last_attempt_at_epoch_millis, last_error,"
                    + " created_at_epoch_millis, updated_at_epoch_millis";
    static final String INSERT_NOTIFICATION =
            "INSERT INTO pipeline_notification_delivery (" + NOTIFICATION_COLUMNS + ") SELECT "
                    + JdbcPipelineSql.placeholders(NOTIFICATION_COLUMNS.split(",").length)
                    + " FROM pipeline_run r JOIN pipeline_stage_run s"
                    + " ON s.tenant_id = r.tenant_id AND s.run_id = r.id"
                    + " WHERE r.tenant_id = ? AND s.id = ? AND r.fencing_token = ?"
                    + " AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED')";
    static final String SELECT_DUE_NOTIFICATIONS =
            "SELECT " + NOTIFICATION_COLUMNS + " FROM pipeline_notification_delivery WHERE status = 'PENDING'"
                    + " AND send_started_at_epoch_millis IS NULL AND next_attempt_at_epoch_millis <= ?"
                    + " ORDER BY next_attempt_at_epoch_millis LIMIT ?";
    static final String UPDATE_DELIVERY = "UPDATE pipeline_notification_delivery SET status = ?, attempts = ?,"
            + " send_started_at_epoch_millis = ?, next_attempt_at_epoch_millis = ?,"
            + " last_attempt_at_epoch_millis = ?, last_error = ?,"
            + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ? AND EXISTS ("
            + " SELECT 1 FROM pipeline_stage_run s JOIN pipeline_run r"
            + " ON r.tenant_id = s.tenant_id AND r.id = s.run_id"
            + " WHERE s.tenant_id = pipeline_notification_delivery.tenant_id"
            + " AND s.id = pipeline_notification_delivery.stage_run_id AND r.fencing_token = ?"
            + " AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED'))";
    static final String UPDATE_CLAIMED_DELIVERY = UPDATE_DELIVERY
            + " AND pipeline_notification_delivery.status = 'PENDING'"
            + " AND pipeline_notification_delivery.next_attempt_at_epoch_millis = ?"
            + " AND pipeline_notification_delivery.attempts = ?";
    static final String UPDATE_CLAIMED_DELIVERY_AFTER_CANCEL =
            "UPDATE pipeline_notification_delivery SET status = ?, attempts = ?,"
                    + " send_started_at_epoch_millis = ?, next_attempt_at_epoch_millis = ?,"
                    + " last_attempt_at_epoch_millis = ?, last_error = ?, updated_at_epoch_millis = ?"
                    + " WHERE tenant_id = ? AND id = ? AND EXISTS ("
                    + " SELECT 1 FROM pipeline_stage_run s JOIN pipeline_run r"
                    + " ON r.tenant_id = s.tenant_id AND r.id = s.run_id"
                    + " WHERE s.tenant_id = pipeline_notification_delivery.tenant_id"
                    + " AND s.id = pipeline_notification_delivery.stage_run_id AND r.fencing_token = ?"
                    + " AND (r.status IN ('QUEUED', 'RUNNING', 'PAUSED')"
                    + " OR (r.status = 'CANCELLED' AND s.cancel_requested_at_epoch_millis IS NOT NULL)))"
                    + " AND pipeline_notification_delivery.status = 'PENDING'"
                    + " AND pipeline_notification_delivery.send_started_at_epoch_millis IS NOT NULL"
                    + " AND pipeline_notification_delivery.next_attempt_at_epoch_millis = ?"
                    + " AND pipeline_notification_delivery.attempts = ?";
    static final String MARK_NOTIFICATION_SEND_STARTED =
            "UPDATE pipeline_notification_delivery SET send_started_at_epoch_millis = ?,"
                    + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ?"
                    + " AND status = 'PENDING' AND send_started_at_epoch_millis IS NULL"
                    + " AND next_attempt_at_epoch_millis = ? AND attempts = ?"
                    + " AND EXISTS (SELECT 1 FROM pipeline_stage_run s JOIN pipeline_run r"
                    + " ON r.tenant_id = s.tenant_id AND r.id = s.run_id"
                    + " WHERE s.tenant_id = pipeline_notification_delivery.tenant_id"
                    + " AND s.id = pipeline_notification_delivery.stage_run_id AND r.fencing_token = ?"
                    + " AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED'))";
    static final String CLAIM_PIPELINE_NOTIFICATION =
            "UPDATE pipeline_notification_delivery SET next_attempt_at_epoch_millis = ?,"
                    + " updated_at_epoch_millis = ? WHERE tenant_id = ? AND id = ?"
                    + " AND status = 'PENDING' AND send_started_at_epoch_millis IS NULL"
                    + " AND next_attempt_at_epoch_millis = ?"
                    + " AND EXISTS (SELECT 1 FROM pipeline_stage_run s JOIN pipeline_run r"
                    + " ON r.tenant_id = s.tenant_id AND r.id = s.run_id"
                    + " WHERE s.tenant_id = pipeline_notification_delivery.tenant_id"
                    + " AND s.id = pipeline_notification_delivery.stage_run_id AND r.fencing_token = ?"
                    + " AND r.status IN ('QUEUED', 'RUNNING', 'PAUSED'))";
}
