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
package com.lightningpom.observability.infra.jdbc.monitor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.observability.core.monitor.MonitorCheck;
import com.lightningpom.observability.core.monitor.MonitorItem;
import com.lightningpom.observability.core.monitor.MonitorKind;
import com.lightningpom.observability.core.monitor.MonitorNotification;
import com.lightningpom.observability.core.monitor.MonitorStatus;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;

/** The monitor store against a migrated SQLite database, including the unique name witness. */
class JdbcMonitorStoreTest {

    private static final Instant AT = Instant.parse("2027-01-02T10:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;

    @Test
    void oneNamePerTenantOnly(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("monitor.db"))) {
            JdbcMonitorStore store = new JdbcMonitorStore(fixture.jdbc());
            store.create(item(UUID.randomUUID(), "web", 1000));
            assertThrows(DataAccessException.class, () -> store.create(item(UUID.randomUUID(), "web", 2000)));
            // Another tenant (a different tenant id) may reuse the same name.
            TenantId other = new TenantId(UUID.randomUUID());
            store.create(new MonitorItem(
                    UUID.randomUUID(),
                    other,
                    "web",
                    new MonitorItem.Config(MonitorKind.HTTP, "https://example.com", null, null),
                    5,
                    30,
                    true,
                    new MonitorItem.RunState(MonitorStatus.UNKNOWN, null, null, null, AT),
                    List.of(),
                    "user-1",
                    AT,
                    "user-1",
                    AT));
        }
    }

    @Test
    void itemCheckAndNotificationRoundTrip(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("monitor.db"))) {
            JdbcMonitorStore store = new JdbcMonitorStore(fixture.jdbc());
            MonitorItem created = item(UUID.randomUUID(), "api", AT.toEpochMilli());
            store.create(created);

            assertEquals(1, store.list(TENANT).size());
            assertFalse(store.nameTaken(TENANT, "api", created.id()));
            assertTrue(store.nameTaken(TENANT, "api", UUID.randomUUID()));
            assertEquals(List.of(TENANT), store.tenantsWithDue(AT.plusSeconds(1)));
            assertEquals(1, store.due(TENANT, AT.plusSeconds(1), 10).size());

            Instant next = AT.plusSeconds(300);
            assertTrue(store.claim(TENANT, created.id(), AT, next));
            assertFalse(store.claim(TENANT, created.id(), AT, next));

            MonitorCheck check = new MonitorCheck(
                    UUID.randomUUID(), TENANT, created.id(), AT, MonitorStatus.UP, 42.0, "HTTP 200", 12);
            MonitorItem after = created.afterCheck(MonitorStatus.UP, AT, "HTTP 200", null, next);
            store.recordCheck(check, after);
            List<MonitorCheck> checks = store.checks(TENANT, created.id(), null, null, 10);
            assertEquals(1, checks.size());
            assertEquals(42.0, checks.get(0).value());
            assertEquals(
                    MonitorStatus.UP,
                    store.find(TENANT, created.id()).orElseThrow().state().status());

            MonitorNotification notification = new MonitorNotification(
                    UUID.randomUUID(),
                    TENANT,
                    created.id(),
                    UUID.randomUUID(),
                    MonitorNotification.Kind.DOWN,
                    MonitorNotification.Status.PENDING,
                    0,
                    null,
                    AT,
                    null);
            store.enqueue(notification);
            assertEquals(1, store.pending(10).size());
            assertEquals(1, store.notifications(TENANT, created.id(), 10).size());
            store.settleNotification(TENANT, notification.id(), MonitorNotification.Status.SENT, 1, null, AT);
            assertTrue(store.pending(10).isEmpty());

            store.delete(TENANT, created.id());
            assertTrue(store.find(TENANT, created.id()).isEmpty());
        }
    }

    private static MonitorItem item(UUID id, String name, long nextCheckAtMillis) {
        return new MonitorItem(
                id,
                TENANT,
                name,
                new MonitorItem.Config(MonitorKind.HTTP, "https://example.com", null, null),
                5,
                30,
                true,
                new MonitorItem.RunState(
                        MonitorStatus.UNKNOWN, null, null, null, Instant.ofEpochMilli(nextCheckAtMillis)),
                List.of(),
                "user-1",
                AT,
                "user-1",
                AT);
    }
}
