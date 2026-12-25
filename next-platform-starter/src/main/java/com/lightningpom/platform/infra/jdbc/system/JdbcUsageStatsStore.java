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
package com.lightningpom.platform.infra.jdbc.system;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.system.UsageStatsStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The tenant's usage picture, aggregated at read time from the event rows. Every statement binds the caller's
 * tenant: the counts are that tenant's rows and the windows are that tenant's events.
 */
public class JdbcUsageStatsStore implements UsageStatsStore {

    private static final String COUNT_AGENTS =
            "SELECT COUNT(*) FROM agent WHERE tenant_id = ? AND kind = 'AGENT' AND revoked_at_epoch_millis IS NULL";
    private static final String COUNT_SCRIPTS = "SELECT COUNT(*) FROM script WHERE tenant_id = ?";
    private static final String COUNT_BUILDS = "SELECT COUNT(*) FROM build_run WHERE tenant_id = ?";
    private static final String COUNT_TRANSFERS = "SELECT COUNT(*) FROM file_transfer WHERE tenant_id = ?";
    private static final String COUNT_ALERTS = "SELECT COUNT(*) FROM alert_rule WHERE tenant_id = ?";

    private static final String BUILD_TIMES =
            "SELECT requested_at_epoch_millis FROM build_run WHERE tenant_id = ? AND requested_at_epoch_millis >= ?";
    private static final String TRANSFER_TIMES =
            "SELECT opened_at_epoch_millis FROM file_transfer WHERE tenant_id = ? AND opened_at_epoch_millis >= ?";
    private static final String ALERT_TIMES =
            "SELECT evaluated_at_epoch_millis FROM alert_event WHERE tenant_id = ? AND evaluated_at_epoch_millis >= ?";

    private final JdbcTemplate jdbc;

    public JdbcUsageStatsStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public UsageCounts counts(TenantId tenant) {
        return new UsageCounts(
                count(COUNT_AGENTS, tenant),
                count(COUNT_SCRIPTS, tenant),
                count(COUNT_BUILDS, tenant),
                count(COUNT_TRANSFERS, tenant),
                count(COUNT_ALERTS, tenant));
    }

    @Override
    public List<Instant> buildsRequestedSince(TenantId tenant, Instant from) {
        return since(BUILD_TIMES, tenant, from);
    }

    @Override
    public List<Instant> transfersOpenedSince(TenantId tenant, Instant from) {
        return since(TRANSFER_TIMES, tenant, from);
    }

    @Override
    public List<Instant> alertsEvaluatedSince(TenantId tenant, Instant from) {
        return since(ALERT_TIMES, tenant, from);
    }

    private long count(String sql, TenantId tenant) {
        Long value = jdbc.queryForObject(sql, Long.class, tenant.toString());
        return value == null ? 0 : value;
    }

    private List<Instant> since(String sql, TenantId tenant, Instant from) {
        List<Instant> out = new ArrayList<>();
        for (Long at : jdbc.queryForList(sql, Long.class, tenant.toString(), from.toEpochMilli())) {
            out.add(Instant.ofEpochMilli(at));
        }
        return out;
    }
}
