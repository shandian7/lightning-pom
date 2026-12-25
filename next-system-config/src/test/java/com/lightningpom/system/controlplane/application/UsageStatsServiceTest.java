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
package com.lightningpom.system.controlplane.application;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.lightningpom.controlplane.application.UsageStatsService;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.platform.infra.jdbc.system.JdbcUsageStatsStore;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class UsageStatsServiceTest {

    @Test
    void countsCurrentRowsAndBuildsADailyTimeline(@TempDir Path dir) {
        DriverManagerDataSource dataSource = new DriverManagerDataSource("jdbc:sqlite:" + dir.resolve("usage.db"));
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("CREATE TABLE agent (tenant_id TEXT, id TEXT, kind TEXT, revoked_at_epoch_millis INTEGER)");
        jdbc.execute("CREATE TABLE script (tenant_id TEXT)");
        jdbc.execute("CREATE TABLE build_run (tenant_id TEXT, requested_at_epoch_millis INTEGER)");
        jdbc.execute("CREATE TABLE file_transfer (tenant_id TEXT, opened_at_epoch_millis INTEGER)");
        jdbc.execute("CREATE TABLE alert_rule (tenant_id TEXT)");
        jdbc.execute("CREATE TABLE alert_event (tenant_id TEXT, evaluated_at_epoch_millis INTEGER)");
        String tenant = TenantId.STANDALONE.toString();
        jdbc.update("INSERT INTO agent VALUES (?, 'a1', 'AGENT', NULL)", tenant);
        jdbc.update("INSERT INTO agent VALUES (?, 'a2', 'AGENT', 1)", tenant);
        jdbc.update("INSERT INTO script VALUES (?)", tenant);
        long now = Instant.parse("2026-11-18T12:00:00Z").toEpochMilli();
        jdbc.update("INSERT INTO build_run VALUES (?, ?)", tenant, now);
        jdbc.update("INSERT INTO build_run VALUES (?, ?)", tenant, now - 86_400_000L);
        jdbc.update("INSERT INTO file_transfer VALUES (?, ?)", tenant, now);
        jdbc.update("INSERT INTO alert_rule VALUES (?)", tenant);
        jdbc.update("INSERT INTO alert_event VALUES (?, ?)", tenant, now);

        UsageStatsService.UsageView view = new UsageStatsService(new JdbcUsageStatsStore(jdbc))
                .read(
                        new Principal("owner-1", TenantId.STANDALONE, Set.of(Role.OWNER)),
                        TenantId.STANDALONE,
                        7,
                        Instant.ofEpochMilli(now));

        assertEquals(1, view.current().agents());
        assertEquals(1, view.current().scripts());
        assertEquals(2, view.current().builds());
        assertEquals(1, view.current().transfers());
        assertEquals(1, view.current().alerts());
        assertEquals(7, view.timeline().size());
        String today =
                Instant.ofEpochMilli(now).atZone(ZoneOffset.UTC).toLocalDate().toString();
        UsageStatsService.DayView last = view.timeline().getLast();
        assertEquals(today, last.day());
        assertEquals(1, last.builds());
        assertEquals(1, last.transfers());
        assertEquals(1, last.alerts());
        assertEquals(1, view.timeline().get(5).builds(), "yesterday's build stays in its own bucket");
    }

    @Test
    void anotherTenantSeesNothingAndTheWindowIsBounded(@TempDir Path dir) {
        DriverManagerDataSource dataSource =
                new DriverManagerDataSource("jdbc:sqlite:" + dir.resolve("usage-empty.db"));
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("CREATE TABLE agent (tenant_id TEXT, id TEXT, kind TEXT, revoked_at_epoch_millis INTEGER)");
        jdbc.execute("CREATE TABLE script (tenant_id TEXT)");
        jdbc.execute("CREATE TABLE build_run (tenant_id TEXT, requested_at_epoch_millis INTEGER)");
        jdbc.execute("CREATE TABLE file_transfer (tenant_id TEXT, opened_at_epoch_millis INTEGER)");
        jdbc.execute("CREATE TABLE alert_rule (tenant_id TEXT)");
        jdbc.execute("CREATE TABLE alert_event (tenant_id TEXT, evaluated_at_epoch_millis INTEGER)");
        UsageStatsService.UsageView view = new UsageStatsService(new JdbcUsageStatsStore(jdbc))
                .read(
                        new Principal("owner-1", TenantId.STANDALONE, Set.of(Role.OWNER)),
                        TenantId.STANDALONE,
                        30,
                        Instant.parse("2026-11-18T12:00:00Z"));
        assertEquals(0, view.current().agents());
        assertEquals(30, view.timeline().size());
    }
}
