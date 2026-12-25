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
package com.lightningpom.asset.infra.jdbc.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentNameAlreadyTakenException;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.audit.AuditChain;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.enroll.EnrollmentRecord;
import com.lightningpom.core.enroll.RegisterAgentUseCase;
import com.lightningpom.platform.infra.jdbc.DatabaseVendor;
import com.lightningpom.platform.infra.jdbc.SqliteFixture;
import com.lightningpom.platform.infra.jdbc.agent.JdbcAgentStore;
import com.lightningpom.platform.infra.jdbc.audit.JdbcAuditRecorder;
import com.lightningpom.platform.infra.jdbc.enroll.JdbcEnrollmentCodeStore;
import com.lightningpom.platform.infra.jdbc.tx.SpringUnitOfWork;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

/**
 * Enrollment is three writes: burn the code, insert the agent, append the audit record. These tests
 * pin that they commit together or not at all, which is behaviour LightningPom never had.
 */
class RegisterAgentAtomicityTest {

    private static final String KEY = "302a300506032b6570032100" + "11".repeat(32);
    private static final String OTHER_KEY = "302a300506032b6570032100" + "22".repeat(32);

    private final Instant now = Instant.parse("2026-11-01T09:00:00Z");

    @Test
    void successfulEnrollmentBurnsTheCodeWritesTheAgentAndAudits(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("enroll.db"))) {
            Ports ports = new Ports(fixture);
            ports.codes.save(
                    new EnrollmentRecord("aa11", TenantId.STANDALONE, "web-01", "admin", now.plusSeconds(300), null));

            Optional<AgentId> id = ports.useCase.register("aa11", KEY, "1.0.0", now);

            assertTrue(id.isPresent());
            assertEquals(1, ports.agents.list(TenantId.STANDALONE).size());
            assertEquals(
                    "web-01",
                    ports.agents
                            .findByName(TenantId.STANDALONE, "web-01")
                            .orElseThrow()
                            .name());

            List<AuditChainEntry> chain = ports.audit.chainAfter(TenantId.STANDALONE, 0, 10);
            assertEquals(1, chain.size());
            assertEquals(RegisterAgentUseCase.ACTION, chain.getFirst().event().action());
            assertTrue(AuditChain.firstViolation(chain).isEmpty());

            assertFalse(ports.useCase.register("aa11", KEY, "1.0.0", now).isPresent());
            assertEquals(1, ports.agents.list(TenantId.STANDALONE).size());
        }
    }

    @Test
    void aClashingNameRollsBackTheWholeEnrollmentIncludingTheSpentCode(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("enroll.db"))) {
            Ports ports = new Ports(fixture);
            ports.codes.save(
                    new EnrollmentRecord("bb22", TenantId.STANDALONE, "web-01", "admin", now.plusSeconds(300), null));
            ports.agents.save(new AgentRecord(
                    new AgentId(UUID.randomUUID()), TenantId.STANDALONE, "web-01", KEY, "1.0.0", now, now, null));

            assertThrows(
                    AgentNameAlreadyTakenException.class,
                    () -> ports.useCase.register("bb22", OTHER_KEY, "1.0.0", now));

            assertNull(
                    ports.codes.find("bb22").orElseThrow().redeemedAt(),
                    "a rolled back enrollment must not burn the code");
            assertEquals(0, ports.audit.chainAfter(TenantId.STANDALONE, 0, 10).size());
            assertEquals(1, ports.agents.list(TenantId.STANDALONE).size());
        }
    }

    @Test
    void unknownCodeProducesNothingAndNoAudit(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("enroll.db"))) {
            Ports ports = new Ports(fixture);

            assertFalse(ports.useCase.register("nope", KEY, "1.0.0", now).isPresent());
            assertEquals(0, ports.agents.list(TenantId.STANDALONE).size());
            assertEquals(0, ports.audit.chainAfter(TenantId.STANDALONE, 0, 10).size());
        }
    }

    private static final class Ports {
        final JdbcEnrollmentCodeStore codes;
        final JdbcAgentStore agents;
        final JdbcAuditRecorder audit;
        final RegisterAgentUseCase useCase;

        Ports(SqliteFixture fixture) {
            codes = new JdbcEnrollmentCodeStore(fixture.jdbc());
            agents = new JdbcAgentStore(fixture.jdbc());
            audit = new JdbcAuditRecorder(fixture.jdbc(), DatabaseVendor.SQLITE);
            useCase = new RegisterAgentUseCase(
                    codes, agents, audit, new SpringUnitOfWork(new DataSourceTransactionManager(fixture.dataSource())));
        }
    }
}
