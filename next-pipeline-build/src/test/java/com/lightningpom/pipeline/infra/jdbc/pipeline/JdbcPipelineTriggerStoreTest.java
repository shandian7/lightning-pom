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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineTrigger;
import com.lightningpom.pipeline.core.pipeline.PipelineTriggerKind;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

/** SQLite semantics for pipeline trigger leases, rate limits and replay records. */
class JdbcPipelineTriggerStoreTest {

    private static final Instant NOW = Instant.parse("2026-11-26T10:00:00Z");

    @Test
    void cronClaimsAreExclusiveAndAdvanceWithTheWinningToken(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("cron-trigger.db"))) {
            JdbcTemplate jdbc = fixture.jdbc();
            JdbcPipelineStore pipelines = new JdbcPipelineStore(
                    jdbc, DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
            JdbcPipelineTriggerStore triggers = new JdbcPipelineTriggerStore(jdbc);
            UUID tenant = UUID.randomUUID();
            PipelineDefinition definition = definition(tenant);
            pipelines.createDefinition(definition);
            triggers.upsertCron(tenant, definition.id(), "*/5 * * * *", "UTC", true, 0, NOW, NOW);
            PipelineTrigger cron = triggers.triggers(tenant, definition.id()).getFirst();

            assertTrue(triggers.claimCron(tenant, cron.id(), NOW, NOW, NOW.plusSeconds(60), "owner-a"));
            assertFalse(triggers.claimCron(tenant, cron.id(), NOW, NOW, NOW.plusSeconds(60), "owner-b"));
            assertFalse(triggers.completeCron(tenant, cron.id(), NOW, "owner-b", NOW.plusSeconds(300), NOW, null, NOW));
            assertTrue(triggers.completeCron(tenant, cron.id(), NOW, "owner-a", NOW.plusSeconds(300), NOW, null, NOW));
            assertEquals(
                    NOW.plusSeconds(300),
                    triggers.triggers(tenant, definition.id()).stream()
                            .filter(row -> row.id().equals(cron.id()))
                            .findFirst()
                            .orElseThrow()
                            .nextFireAt());
        }
    }

    @Test
    void v2UpdatesAreCompareAndSetAndDeleteAddressesOneTrigger(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("trigger-v2.db"))) {
            JdbcTemplate jdbc = fixture.jdbc();
            JdbcPipelineStore pipelines = new JdbcPipelineStore(
                    jdbc, DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
            JdbcPipelineTriggerStore triggers = new JdbcPipelineTriggerStore(jdbc);
            UUID tenant = UUID.randomUUID();
            PipelineDefinition definition = definition(tenant);
            pipelines.createDefinition(definition);
            triggers.upsertCron(tenant, definition.id(), "0 0 * * *", "UTC", true, 0, NOW, NOW);
            PipelineTrigger cron = triggers.triggers(tenant, definition.id()).getFirst();

            assertEquals(
                    cron.id(), triggers.find(tenant, cron.id()).orElseThrow().id());
            assertTrue(triggers.find(UUID.randomUUID(), cron.id()).isEmpty());

            // The version read before the first write is stale after it: the second update must lose.
            assertTrue(triggers.updateCron(
                    tenant,
                    cron.id(),
                    "0 6 * * *",
                    "Asia/Shanghai",
                    false,
                    NOW.plusSeconds(3600),
                    NOW,
                    NOW.plusSeconds(1)));
            assertFalse(triggers.updateCron(
                    tenant, cron.id(), "0 7 * * *", "UTC", true, NOW.plusSeconds(7200), NOW, NOW.plusSeconds(2)));

            PipelineTrigger updated = triggers.find(tenant, cron.id()).orElseThrow();
            assertEquals("0 6 * * *", updated.cronExpression());
            assertEquals("Asia/Shanghai", updated.timezone());
            assertFalse(updated.enabled());

            assertTrue(triggers.deleteById(tenant, cron.id()));
            assertFalse(triggers.deleteById(tenant, cron.id()));
            assertTrue(triggers.find(tenant, cron.id()).isEmpty());
        }
    }

    @Test
    void hookRateLimitReplayRotationAndTenantIsolation(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("hook-trigger.db"))) {
            JdbcTemplate jdbc = fixture.jdbc();
            JdbcPipelineStore pipelines = new JdbcPipelineStore(
                    jdbc, DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
            JdbcPipelineTriggerStore triggers = new JdbcPipelineTriggerStore(jdbc);
            UUID tenant = UUID.randomUUID();
            PipelineDefinition definition = definition(tenant);
            pipelines.createDefinition(definition);
            triggers.upsertHook(tenant, definition.id(), true, 60, new SealedSecret("v1:cipher", 1), NOW);
            PipelineTrigger hook = triggers.findHook(triggers.triggers(tenant, definition.id())
                            .getFirst()
                            .id())
                    .orElseThrow();

            assertTrue(triggers.claimHook(tenant, hook.id(), NOW, 60));
            assertFalse(triggers.claimHook(tenant, hook.id(), NOW.plusSeconds(1), 60));
            assertTrue(triggers.reserveHookRequest(
                    tenant, hook.id(), "event-1", NOW.getEpochSecond(), "a".repeat(64), NOW));
            assertFalse(triggers.reserveHookRequest(
                    tenant, hook.id(), "event-1", NOW.getEpochSecond(), "a".repeat(64), NOW));
            assertTrue(
                    triggers.rotateHookSecret(tenant, hook.id(), new SealedSecret("v2:fresh", 2), NOW.plusSeconds(2)));
            assertEquals(2, triggers.findHook(hook.id()).orElseThrow().secret().keyVersion());
            assertTrue(triggers.triggers(UUID.randomUUID(), definition.id()).isEmpty());
            assertTrue(triggers.delete(tenant, definition.id(), PipelineTriggerKind.HOOK));
            assertTrue(triggers.findHook(hook.id()).isEmpty());
        }
    }

    @Test
    void oneTriggerIdCannotBelongToTwoTenants(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("trigger-id.db"))) {
            JdbcTemplate jdbc = fixture.jdbc();
            JdbcPipelineStore pipelines = new JdbcPipelineStore(
                    jdbc, DatabaseVendor.SQLITE, new DataSourceTransactionManager(fixture.dataSource()));
            UUID firstTenant = UUID.randomUUID();
            UUID secondTenant = UUID.randomUUID();
            PipelineDefinition first = definition(firstTenant);
            PipelineDefinition second = definition(secondTenant);
            pipelines.createDefinition(first);
            pipelines.createDefinition(second);
            UUID triggerId = UUID.randomUUID();
            String insert = "INSERT INTO pipeline_trigger (tenant_id, id, definition_id, kind, cron_expression,"
                    + " timezone, enabled, next_fire_at_epoch_millis, min_interval_seconds, created_at_epoch_millis,"
                    + " updated_at_epoch_millis) VALUES (?, ?, ?, 'CRON', '0 0 * * *', 'UTC', 1, ?, 0, ?, ?)";
            jdbc.update(
                    insert,
                    firstTenant.toString(),
                    triggerId.toString(),
                    first.id().toString(),
                    NOW.toEpochMilli(),
                    NOW.toEpochMilli(),
                    NOW.toEpochMilli());
            assertThrows(
                    DataAccessException.class,
                    () -> jdbc.update(
                            insert,
                            secondTenant.toString(),
                            triggerId.toString(),
                            second.id().toString(),
                            NOW.toEpochMilli(),
                            NOW.toEpochMilli(),
                            NOW.toEpochMilli()));
        }
    }

    private static PipelineDefinition definition(UUID tenant) {
        return new PipelineDefinition(
                UUID.randomUUID(), tenant, "triggered", "", true, 1, 1, "owner", NOW, "owner", NOW, null, List.of());
    }
}
