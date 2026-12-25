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
package com.lightningpom.platform.infra.jdbc.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentLabel;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdbcAgentLabelStoreTest {

    @Test
    void aLabelUpsertsAndStaysTenantScoped(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("labels.db"))) {
            JdbcAgentLabelStore store = new JdbcAgentLabelStore(fixture.jdbc(), false);
            AgentId agent = AgentId.random();
            Instant at = Instant.parse("2026-11-18T10:00:00Z");
            store.save(new AgentLabel(TenantId.STANDALONE, agent, "env", "prod", at));
            store.save(new AgentLabel(TenantId.STANDALONE, agent, "role", "web", at));

            assertEquals(2, store.list(TenantId.STANDALONE, agent).size());
            assertEquals(
                    2,
                    store.listAll(TenantId.STANDALONE, ResolvedScope.all(), "observer-1")
                            .size());
            // A CUSTOM AGENT scope is a set of agent ids on the row's agent_id column: another machine's
            // labels are pushed down in SQL, not filtered in memory.
            assertEquals(
                    0,
                    store.listAll(
                                    TenantId.STANDALONE,
                                    new ResolvedScope(false, false, Set.of(UUID.randomUUID())),
                                    "observer-1")
                            .size());
            assertEquals(
                    2,
                    store.listAll(
                                    TenantId.STANDALONE,
                                    new ResolvedScope(false, false, Set.of(agent.value())),
                                    "observer-1")
                            .size());
            assertEquals(
                    "prod", store.list(TenantId.STANDALONE, agent).getFirst().value());

            store.save(new AgentLabel(TenantId.STANDALONE, agent, "env", "staging", at.plusSeconds(1)));
            assertEquals(
                    "staging", store.list(TenantId.STANDALONE, agent).getFirst().value());
            assertEquals(2, store.list(TenantId.STANDALONE, agent).size());

            assertTrue(store.delete(TenantId.STANDALONE, agent, "env"));
            assertFalse(store.delete(TenantId.STANDALONE, agent, "env"));
            assertEquals(1, store.list(TenantId.STANDALONE, agent).size());
            assertEquals(0, store.list(new TenantId(UUID.randomUUID()), agent).size());
        }
    }
}
