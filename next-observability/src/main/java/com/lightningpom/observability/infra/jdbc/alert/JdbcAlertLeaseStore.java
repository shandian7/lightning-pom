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
package com.lightningpom.observability.infra.jdbc.alert;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.alert.AlertLeaseStore;
import java.time.Instant;
import java.util.List;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The per-tenant lease. The condition is the whole lock: an update only succeeds while the row is absent,
 * expired, or already owned by this instance; a second instance finds zero rows and skips.
 */
public class JdbcAlertLeaseStore implements AlertLeaseStore {

    private static final String DUE = "SELECT r.tenant_id FROM alert_rule r"
            + " LEFT JOIN alert_eval_lease l ON l.tenant_id = r.tenant_id"
            + " WHERE r.enabled = TRUE AND (l.tenant_id IS NULL OR l.claimed_until_epoch_millis <= ?)"
            + " GROUP BY r.tenant_id"
            + " ORDER BY COALESCE(MAX(l.last_evaluated_at_epoch_millis), 0) LIMIT ?";

    private static final String CLAIM = "UPDATE alert_eval_lease SET owner = ?, claimed_until_epoch_millis = ?"
            + " WHERE tenant_id = ? AND (claimed_until_epoch_millis <= ? OR owner = ?)";

    private static final String INSERT =
            "INSERT INTO alert_eval_lease (tenant_id, owner, claimed_until_epoch_millis, last_evaluated_at_epoch_millis)"
                    + " VALUES (?, ?, ?, ?)";

    private static final String FINISH = "UPDATE alert_eval_lease SET claimed_until_epoch_millis = ?,"
            + " last_evaluated_at_epoch_millis = ? WHERE tenant_id = ? AND owner = ?";

    private final JdbcTemplate jdbc;

    public JdbcAlertLeaseStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<TenantId> due(Instant now, int limit) {
        return jdbc.query(DUE, (row, index) -> TenantId.parse(row.getString(1)), now.toEpochMilli(), limit);
    }

    @Override
    public boolean claim(TenantId tenant, String owner, Instant now, Instant until) {
        int updated = jdbc.update(CLAIM, owner, until.toEpochMilli(), tenant.toString(), now.toEpochMilli(), owner);
        if (updated > 0) {
            return true;
        }
        try {
            jdbc.update(INSERT, tenant.toString(), owner, until.toEpochMilli(), 0L);
            return true;
        } catch (DataAccessException _) {
            return false;
        }
    }

    @Override
    public void finish(TenantId tenant, String owner, Instant now) {
        jdbc.update(FINISH, now.toEpochMilli(), now.toEpochMilli(), tenant.toString(), owner);
    }
}
