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
package com.lightningpom.platform.infra.jdbc.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.service.ServiceRuntime;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.lightningpom.protocol.ServiceActualState;
import com.lightningpom.protocol.ServiceDesiredState;
import com.lightningpom.protocol.ServiceHealth;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdbcServiceRuntimeStoreTest {

    private static final Instant AT = Instant.parse("2026-11-18T09:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final UUID SERVICE = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
    private static final UUID AGENT = UUID.fromString("00000000-0000-0000-0000-0000000000a1");

    @Test
    void aReportRoundTripsIncludingTheCrashWindow(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("runtime.db"))) {
            JdbcServiceRuntimeStore store = new JdbcServiceRuntimeStore(fixture.jdbc(), DatabaseVendor.SQLITE);
            store.upsert(new ServiceRuntime(
                    TENANT,
                    SERVICE,
                    AGENT,
                    ServiceDesiredState.RUNNING,
                    ServiceActualState.FAILED,
                    4242L,
                    137,
                    5,
                    List.of(AT.toEpochMilli(), AT.toEpochMilli() + 1),
                    "process exited 137",
                    AT,
                    3,
                    ServiceHealth.UNHEALTHY,
                    "connect refused"));

            ServiceRuntime read = store.find(TENANT, SERVICE).orElseThrow();
            assertEquals(AGENT, read.agentId());
            assertEquals(ServiceDesiredState.RUNNING, read.desiredState());
            assertEquals(ServiceActualState.FAILED, read.actualState());
            assertEquals(4242L, read.pid());
            assertEquals(137, read.exitCode());
            assertEquals(5, read.restartCount());
            assertEquals(List.of(AT.toEpochMilli(), AT.toEpochMilli() + 1), read.crashTimestamps());
            assertEquals("process exited 137", read.lastError());
            assertEquals(AT, read.reportedAt());
            assertEquals(3, read.definitionVersion());
            assertEquals(ServiceHealth.UNHEALTHY, read.health());
            assertEquals("connect refused", read.probeError());
            assertTrue(store.find(new TenantId(UUID.randomUUID()), SERVICE).isEmpty(), "the mirror is tenant scoped");
        }
    }

    @Test
    void theAlertScanSeesOnlyThisTenantsRuntimeRows(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("runtime.db"))) {
            JdbcServiceRuntimeStore store = new JdbcServiceRuntimeStore(fixture.jdbc(), DatabaseVendor.SQLITE);
            TenantId other = new TenantId(UUID.randomUUID());
            store.upsert(runtime(TENANT, SERVICE, 1));
            store.upsert(runtime(TENANT, UUID.randomUUID(), 2));
            store.upsert(runtime(other, UUID.randomUUID(), 3));

            List<ServiceRuntime> rows = store.list(TENANT);

            assertEquals(2, rows.size());
            assertTrue(rows.stream().allMatch(row -> row.tenant().equals(TENANT)));
            assertEquals(SERVICE, rows.getFirst().serviceId());
        }
    }

    @Test
    void aSecondReportReplacesTheWholeRow(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("runtime.db"))) {
            JdbcServiceRuntimeStore store = new JdbcServiceRuntimeStore(fixture.jdbc(), DatabaseVendor.SQLITE);
            store.upsert(new ServiceRuntime(
                    TENANT,
                    SERVICE,
                    AGENT,
                    ServiceDesiredState.RUNNING,
                    ServiceActualState.FAILED,
                    null,
                    137,
                    5,
                    List.of(AT.toEpochMilli()),
                    "crashed",
                    AT,
                    2));
            store.upsert(new ServiceRuntime(
                    TENANT,
                    SERVICE,
                    AGENT,
                    ServiceDesiredState.STOPPED,
                    ServiceActualState.STOPPED,
                    null,
                    null,
                    0,
                    List.of(),
                    null,
                    AT.plusSeconds(30),
                    3));

            ServiceRuntime read = store.find(TENANT, SERVICE).orElseThrow();
            assertEquals(ServiceDesiredState.STOPPED, read.desiredState());
            assertEquals(ServiceActualState.STOPPED, read.actualState());
            assertEquals(0, read.restartCount());
            assertEquals(List.of(), read.crashTimestamps());
            assertEquals(null, read.exitCode());
            assertEquals(null, read.lastError());
            assertEquals(3, read.definitionVersion());
        }
    }

    @Test
    void aForgottenMirrorStaysForgotten(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("runtime.db"))) {
            JdbcServiceRuntimeStore store = new JdbcServiceRuntimeStore(fixture.jdbc(), DatabaseVendor.SQLITE);
            store.upsert(new ServiceRuntime(
                    TENANT,
                    SERVICE,
                    AGENT,
                    ServiceDesiredState.RUNNING,
                    ServiceActualState.RUNNING,
                    1L,
                    null,
                    0,
                    List.of(),
                    null,
                    AT,
                    1));

            assertTrue(store.delete(TENANT, SERVICE));
            assertFalse(store.delete(TENANT, SERVICE));
            assertTrue(store.find(TENANT, SERVICE).isEmpty());
        }
    }

    private static ServiceRuntime runtime(TenantId tenant, UUID service, int version) {
        return new ServiceRuntime(
                tenant,
                service,
                AGENT,
                ServiceDesiredState.RUNNING,
                ServiceActualState.FAILED,
                null,
                1,
                5,
                List.of(),
                "crashed",
                AT,
                version);
    }
}
