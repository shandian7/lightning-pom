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
package com.lightningpom.asset.infra.jdbc.session;

import static com.lightningpom.core.port.AgentSessionRegistry.Registration;
import static com.lightningpom.core.port.AgentSessionRegistry.SessionState;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.port.AgentSessionRegistry;
import com.lightningpom.core.port.AgentSessionTaskCipher;
import com.lightningpom.core.port.AgentSessionTaskStore;
import com.lightningpom.gateway.infra.jdbc.session.JdbcAgentSessionRegistry;
import com.lightningpom.gateway.infra.jdbc.session.JdbcAgentSessionTaskStore;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.lightningpom.platform.infra.jdbc.agent.JdbcAgentStore;
import com.lightningpom.platform.tck.support.DirectUnitOfWork;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdbcAgentSessionRegistryTest {

    private static final Instant NOW = Instant.parse("2026-11-25T00:00:00Z");

    @Test
    void aNewGenerationFencesTheOldSessionAndQueuesItsDisconnect(@TempDir Path dir) {
        try (SqliteFixture db = new SqliteFixture(dir.resolve("registry.db"))) {
            Fixture fixture = new Fixture(db);
            Registration first = fixture.registry
                    .registerPending(
                            fixture.agent.tenant(),
                            fixture.agent.id(),
                            "s-1",
                            "owner-a",
                            0,
                            NOW,
                            Duration.ofSeconds(60))
                    .orElseThrow();
            assertTrue(fixture.registry.activate(
                    fixture.agent.tenant(),
                    fixture.agent.id(),
                    "s-1",
                    "owner-a",
                    first.route().generation(),
                    0,
                    NOW,
                    "1.0.0",
                    true,
                    NOW.plusSeconds(60)));
            assertTrue(fixture.registry
                    .findActive(fixture.agent.tenant(), fixture.agent.id(), NOW)
                    .isPresent());

            Registration second = fixture.registry
                    .registerPending(
                            fixture.agent.tenant(),
                            fixture.agent.id(),
                            "s-2",
                            "owner-b",
                            0,
                            NOW.plusSeconds(1),
                            Duration.ofSeconds(60))
                    .orElseThrow();
            assertTrue(second.previous().isPresent());
            assertEquals("s-1", second.previous().orElseThrow().sessionId());
            assertFalse(fixture.registry.heartbeat(
                    fixture.agent.tenant(),
                    fixture.agent.id(),
                    "s-1",
                    "owner-a",
                    first.route().generation(),
                    0,
                    NOW.plusSeconds(2),
                    NOW.plusSeconds(62)));
            assertEquals(
                    1,
                    fixture.tasks.dueForOwner("owner-a", NOW.plusSeconds(1), 10).size());
            assertTrue(fixture.registry.activate(
                    fixture.agent.tenant(),
                    fixture.agent.id(),
                    "s-2",
                    "owner-b",
                    second.route().generation(),
                    0,
                    NOW.plusSeconds(2),
                    "1.0.0",
                    true,
                    NOW.plusSeconds(62)));
            assertEquals(
                    SessionState.ACTIVE,
                    fixture.registry
                            .findActive(fixture.agent.tenant(), fixture.agent.id(), NOW.plusSeconds(2))
                            .orElseThrow()
                            .state());
        }
    }

    @Test
    void revocationQueuesTheCurrentOwnersDisconnect(@TempDir Path dir) {
        try (SqliteFixture db = new SqliteFixture(dir.resolve("revoke.db"))) {
            Fixture fixture = new Fixture(db);
            Registration registration = fixture.registry
                    .registerPending(
                            fixture.agent.tenant(),
                            fixture.agent.id(),
                            "s-1",
                            "owner-b",
                            0,
                            NOW,
                            Duration.ofSeconds(60))
                    .orElseThrow();
            fixture.agents.markRevoked(fixture.agent.tenant(), fixture.agent.id(), NOW.plusSeconds(1));
            fixture.registry.revoked(fixture.agent.tenant(), fixture.agent.id(), "revoked", NOW.plusSeconds(1));

            assertFalse(fixture.registry.activate(
                    fixture.agent.tenant(),
                    fixture.agent.id(),
                    "s-1",
                    "owner-b",
                    registration.route().generation(),
                    0,
                    NOW.plusSeconds(2),
                    "1.0.0",
                    true,
                    NOW.plusSeconds(62)));
            assertEquals(
                    1,
                    fixture.tasks.dueForOwner("owner-b", NOW.plusSeconds(1), 10).size());
            fixture.registry.close(
                    fixture.agent.tenant(),
                    fixture.agent.id(),
                    "s-1",
                    "owner-b",
                    registration.route().generation());
            assertEquals(
                    "REVOKED",
                    db.jdbc()
                            .queryForObject(
                                    "SELECT active_session_state FROM agent WHERE tenant_id = ? AND id = ?",
                                    String.class,
                                    fixture.agent.tenant().toString(),
                                    fixture.agent.id().toString()));
        }
    }

    private static final class Fixture {
        private final JdbcAgentStore agents;
        private final AgentRecord agent;
        private final AgentSessionTaskStore tasks;
        private final AgentSessionRegistry registry;

        private Fixture(SqliteFixture fixture) {
            agents = new JdbcAgentStore(fixture.jdbc());
            agent = new AgentRecord(
                    AgentId.random(), TenantId.STANDALONE, "cluster-agent", "key", "1.0.0", NOW, NOW, null);
            agents.save(agent);
            tasks = new JdbcAgentSessionTaskStore(fixture.jdbc());
            AgentSessionTaskCipher cipher = new AgentSessionTaskCipher() {
                @Override
                public SealedSecret seal(
                        com.lightningpom.core.port.AgentSessionTaskStore.TaskMetadata metadata, String plaintext) {
                    return new SealedSecret("v1:" + plaintext, 1);
                }

                @Override
                public String open(
                        com.lightningpom.core.port.AgentSessionTaskStore.TaskMetadata metadata, SealedSecret sealed) {
                    return sealed.ciphertext().substring(3);
                }
            };
            registry =
                    new JdbcAgentSessionRegistry(fixture.jdbc(), tasks, cipher, DirectUnitOfWork.INSTANCE, "owner-a");
        }
    }
}
