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
package com.lightningpom.asset.infra.jdbc.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.core.service.ServiceDefinition;
import com.lightningpom.asset.core.service.ServiceNameTakenException;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.lightningpom.protocol.ServiceProbe;
import com.lightningpom.protocol.ServiceRestartPolicy;
import com.lightningpom.protocol.ServiceRunMode;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdbcServiceDefinitionStoreTest {

    private static final Instant AT = Instant.parse("2026-11-18T09:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final UUID AGENT = UUID.fromString("00000000-0000-0000-0000-0000000000a1");

    @Test
    void aDefinitionRoundTripsWithItsSealedEnvironment(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("services.db"))) {
            JdbcServiceDefinitionStore store = new JdbcServiceDefinitionStore(fixture.jdbc());
            ServiceDefinition definition = definition(TENANT, AGENT, "web", 1);
            store.create(definition);

            ServiceDefinition read = store.find(TENANT, definition.id()).orElseThrow();
            assertEquals("web", read.name());
            assertEquals(ServiceRunMode.JAR, read.runMode());
            assertEquals("com.acme.Main", read.mainClass());
            assertEquals("-Xmx128m", read.jvmArgs());
            assertEquals("--port 8080", read.args());
            assertEquals(null, read.command());
            assertEquals(null, read.scriptId());
            assertEquals("/srv/app", read.workingDirectory());
            assertEquals("sealed-env", read.environment().ciphertext());
            assertEquals(2, read.environment().keyVersion());
            assertEquals(ServiceRestartPolicy.ON_FAILURE, read.restartPolicy());
            assertFalse(read.autoStart());
            assertEquals(10L * 1024 * 1024, read.logMaxBytes());
            assertEquals(5, read.logKeepFiles());
            assertEquals(1, read.version());
            assertEquals(AT, read.createdAt());
            assertEquals(AT, read.updatedAt());
            assertEquals(1, store.listByAgent(TENANT, AGENT).size());
            assertEquals(
                    1,
                    store.page(TENANT, ResolvedScope.all(), "observer-1", PageRequest.of(1, 20))
                            .total());
            assertTrue(
                    store.listByAgent(new TenantId(UUID.randomUUID()), AGENT).isEmpty(),
                    "another tenant sees none of these rows");
        }
    }

    @Test
    void aProbeRoundTripsAcrossTcpAndHttpShapes(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("services.db"))) {
            JdbcServiceDefinitionStore store = new JdbcServiceDefinitionStore(fixture.jdbc());
            ServiceDefinition tcp = definition(TENANT, AGENT, "tcp", 1)
                    .updated(
                            "tcp",
                            ServiceRunMode.FILE,
                            null,
                            null,
                            null,
                            "run.sh",
                            null,
                            "/srv/app",
                            null,
                            ServiceRestartPolicy.NEVER,
                            false,
                            1024,
                            1,
                            ServiceProbe.tcp(8080, 10, 2),
                            "operator-1",
                            AT);
            ServiceDefinition http = definition(TENANT, AGENT, "http", 1)
                    .updated(
                            "http",
                            ServiceRunMode.FILE,
                            null,
                            null,
                            null,
                            "run.sh",
                            null,
                            "/srv/app",
                            null,
                            ServiceRestartPolicy.NEVER,
                            false,
                            1024,
                            1,
                            ServiceProbe.http(8081, "/health", 15, 4),
                            "operator-1",
                            AT);
            store.create(tcp);
            store.create(http);

            ServiceDefinition readTcp = store.find(TENANT, tcp.id()).orElseThrow();
            assertEquals(8080, readTcp.probe().port());
            assertEquals(10, readTcp.probe().intervalSeconds());
            assertEquals(2, readTcp.probe().failureThreshold());
            assertEquals(null, readTcp.probe().path());
            ServiceDefinition readHttp = store.find(TENANT, http.id()).orElseThrow();
            assertEquals("/health", readHttp.probe().path());
            assertEquals(15, readHttp.probe().intervalSeconds());
            assertEquals(4, readHttp.probe().failureThreshold());
        }
    }

    @Test
    void anEditMovesTheVersionAndReplacesTheEnvelope(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("services.db"))) {
            JdbcServiceDefinitionStore store = new JdbcServiceDefinitionStore(fixture.jdbc());
            ServiceDefinition created = definition(TENANT, AGENT, "web", 1);
            store.create(created);

            ServiceDefinition edited = created.updated(
                    "web-2",
                    ServiceRunMode.FILE,
                    null,
                    null,
                    null,
                    "run.sh",
                    null,
                    "/srv/app2",
                    null,
                    ServiceRestartPolicy.ALWAYS,
                    true,
                    4L * 1024 * 1024,
                    3,
                    "operator-1",
                    AT.plusSeconds(60));
            store.update(edited);

            ServiceDefinition read = store.find(TENANT, created.id()).orElseThrow();
            assertEquals("web-2", read.name());
            assertEquals(ServiceRunMode.FILE, read.runMode());
            assertEquals("run.sh", read.command());
            assertEquals(2, read.version());
            assertEquals(ServiceRestartPolicy.ALWAYS, read.restartPolicy());
            assertTrue(read.autoStart());
            assertEquals(null, read.environment(), "the editor cleared the variables, so the envelope is gone");
            assertEquals("operator-1", read.updatedBy());
        }
    }

    /**
     * The witness {@code ConstraintIndexInventoryTest} names for {@code uq_service_definition_name}: the second
     * insert has to meet the index, not a read-then-write in this adapter. The same name on another agent (and
     * the same name in another tenant) is another row, because a service name is unique per machine.
     */
    @Test
    void oneNamePerAgentOnly(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("services.db"))) {
            JdbcServiceDefinitionStore store = new JdbcServiceDefinitionStore(fixture.jdbc());
            store.create(definition(TENANT, AGENT, "web", 1));

            assertThrows(ServiceNameTakenException.class, () -> store.create(definition(TENANT, AGENT, "web", 1)));

            UUID otherAgent = UUID.fromString("00000000-0000-0000-0000-0000000000a2");
            store.create(definition(TENANT, otherAgent, "web", 1));
            store.create(definition(new TenantId(UUID.randomUUID()), AGENT, "web", 1));
            assertEquals(1, store.listByAgent(TENANT, AGENT).size());
            assertEquals(1, store.listByAgent(TENANT, otherAgent).size());
        }
    }

    @Test
    void thePageIsTenantScopedAndOrderedByName(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("services.db"))) {
            JdbcServiceDefinitionStore store = new JdbcServiceDefinitionStore(fixture.jdbc());
            store.create(definition(TENANT, AGENT, "zulu", 1));
            store.create(definition(TENANT, AGENT, "alpha", 1));

            var page = store.page(TENANT, ResolvedScope.all(), "observer-1", PageRequest.of(1, 1));
            assertEquals(2, page.total());
            assertEquals(1, page.records().size());
            assertEquals("alpha", page.records().getFirst().name());
            assertEquals(
                    0,
                    store.page(
                                    new TenantId(UUID.randomUUID()),
                                    ResolvedScope.all(),
                                    "observer-1",
                                    PageRequest.of(1, 20))
                            .total());
        }
    }

    @Test
    void aForgottenRowStaysForgottenAndTheDeleteIsHonest(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("services.db"))) {
            JdbcServiceDefinitionStore store = new JdbcServiceDefinitionStore(fixture.jdbc());
            ServiceDefinition created = definition(TENANT, AGENT, "web", 1);
            store.create(created);

            assertTrue(store.delete(TENANT, created.id()));
            assertFalse(store.delete(TENANT, created.id()));
            assertTrue(store.find(TENANT, created.id()).isEmpty());
        }
    }

    private static ServiceDefinition definition(TenantId tenant, UUID agent, String name, long version) {
        return new ServiceDefinition(
                UUID.randomUUID(),
                tenant,
                agent,
                name,
                ServiceRunMode.JAR,
                "com.acme.Main",
                "-Xmx128m",
                "--port 8080",
                null,
                null,
                "/srv/app",
                new SealedSecret("sealed-env", 2),
                ServiceRestartPolicy.ON_FAILURE,
                false,
                10L * 1024 * 1024,
                5,
                version,
                "owner-1",
                AT,
                "owner-1",
                AT);
    }
}
