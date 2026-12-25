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
package com.lightningpom.audit.infra.jdbc.audit;

import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Drains the writers' outbox into the audit read model.
 *
 * <p>A row is first upserted into the read model and then deleted from the outbox. If the process dies
 * between the two statements, the next pass replays the row and the upsert does nothing; the read model
 * is keyed by the same (service, tenant, seq) as the chain, so delivery is at-least-once with an
 * idempotent consumer. Nothing is deleted before it is materialized.
 */
public final class AuditOutboxRelay {

    private static final Logger LOG = LoggerFactory.getLogger(AuditOutboxRelay.class);

    private static final String SELECT_BATCH =
            "SELECT service, tenant_id, seq, event_id, actor, action, target, detail, occurred_at_epoch_millis,"
                    + " prev_hash, hash FROM audit_outbox ORDER BY occurred_at_epoch_millis, service, seq LIMIT ?";

    private static final String COLUMNS = " (service, tenant_id, seq, event_id, actor, action, target, detail,"
            + " occurred_at_epoch_millis, prev_hash, hash)";

    private final JdbcTemplate jdbc;
    private final String upsert;
    private final String delete;

    public AuditOutboxRelay(JdbcTemplate jdbc, DatabaseVendor vendor) {
        this.jdbc = jdbc;
        String prefix = switch (vendor) {
            case SQLITE -> "INSERT OR IGNORE INTO audit_read_event";
            case MYSQL -> "INSERT IGNORE INTO audit_read_event";
            case POSTGRESQL -> "INSERT INTO audit_read_event";
        };
        String suffix = vendor == DatabaseVendor.POSTGRESQL ? " ON CONFLICT (service, tenant_id, seq) DO NOTHING" : "";
        this.upsert = prefix + COLUMNS + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)" + suffix;
        this.delete = "DELETE FROM audit_outbox WHERE service = ? AND tenant_id = ? AND seq = ?";
    }

    @Scheduled(initialDelay = 1000, fixedDelay = 500)
    public void drain() {
        List<Map<String, Object>> batch = jdbc.queryForList(SELECT_BATCH, 500);
        for (Map<String, Object> row : batch) {
            jdbc.update(
                    upsert,
                    row.get("service"),
                    row.get("tenant_id"),
                    row.get("seq"),
                    row.get("event_id"),
                    row.get("actor"),
                    row.get("action"),
                    row.get("target"),
                    row.get("detail"),
                    row.get("occurred_at_epoch_millis"),
                    row.get("prev_hash"),
                    row.get("hash"));
            jdbc.update(delete, row.get("service"), row.get("tenant_id"), row.get("seq"));
        }
        if (!batch.isEmpty()) {
            LOG.debug("relayed {} audit outbox rows", batch.size());
        }
    }
}
