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
package com.lightningpom.identity.infra.jdbc.identity.rbac;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JdbcResourceDirectoryTest {

    private static final Instant AT = Instant.parse("2026-11-15T00:00:00Z");

    @Test
    void anAgentIdMustBelongToTheTenantAndHistoricalTypesAreNotChecked(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("directory.db"))) {
            TenantId tenant = new TenantId(UUID.randomUUID());
            UUID agent = UUID.randomUUID();
            UUID foreign = UUID.randomUUID();
            fixture.jdbc()
                    .update(
                            "INSERT INTO tenant (id, display_name, created_at_epoch_millis) VALUES (?, ?, ?)",
                            tenant.toString(),
                            "directory",
                            AT.toEpochMilli());
            fixture.jdbc()
                    .update(
                            "INSERT INTO agent (tenant_id, id, name, public_key, agent_version,"
                                    + " enrolled_at_epoch_millis, last_seen_at_epoch_millis)"
                                    + " VALUES (?, ?, ?, ?, ?, ?, ?)",
                            tenant.toString(),
                            agent.toString(),
                            "agent-one",
                            "00",
                            "1.0",
                            AT.toEpochMilli(),
                            AT.toEpochMilli());

            JdbcResourceDirectory directory = new JdbcResourceDirectory(fixture.jdbc());
            assertTrue(
                    directory.missing(tenant, ResourceType.AGENT, Set.of(agent)).isEmpty());
            assertEquals(Set.of(foreign), directory.missing(tenant, ResourceType.AGENT, Set.of(agent, foreign)));
            assertTrue(directory.missing(tenant, ResourceType.AGENT, Set.of()).isEmpty());
            assertTrue(directory
                    .missing(tenant, ResourceType.BUILD_RUN, Set.of(foreign))
                    .isEmpty());
        }
    }
}
