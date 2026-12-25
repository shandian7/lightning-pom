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
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentNameAlreadyTakenException;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.audit.AuditChain;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.enroll.EnrollmentRecord;
import com.lightningpom.core.enroll.RegisterRunnerUseCase;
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
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

/**
 * The runner joins through the same code machinery with the same atomicity promise; what differs is the
 * row's kind - the machine lands in the build domain's roster, not the dispatchable fleet, and the chain
 * says so under the build family's verb.
 */
class RegisterRunnerAtomicityTest {

    private static final String KEY = "302a300506032b6570032100" + "11".repeat(32);
    private static final String OTHER_KEY = "302a300506032b6570032100" + "22".repeat(32);

    private final Instant now = Instant.parse("2026-11-14T09:00:00Z");

    @Test
    void aRunnerEnrollsIntoItsOwnKindAndTheChainNamesTheBuildVerb(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("runner-enroll.db"))) {
            Ports ports = new Ports(fixture);
            ports.codes.save(
                    new EnrollmentRecord("cc33", TenantId.STANDALONE, "build-01", "admin", now.plusSeconds(300), null));

            Optional<AgentId> id = ports.useCase.register("cc33", KEY, "1.0.0", now);

            assertTrue(id.isPresent());
            // The runner is invisible to the fleet read and visible to the build read.
            assertEquals(0, ports.agents.list(TenantId.STANDALONE).size());
            assertEquals(1, ports.agents.listRunners(TenantId.STANDALONE).size());
            AgentRecord runner =
                    ports.agents.findByName(TenantId.STANDALONE, "build-01").orElseThrow();
            assertEquals(SubjectKind.RUNNER, runner.kind());
            assertEquals("build-01", runner.name());

            List<AuditChainEntry> chain = ports.audit.chainAfter(TenantId.STANDALONE, 0, 10);
            assertEquals(1, chain.size());
            assertEquals(RegisterRunnerUseCase.ACTION, chain.getFirst().event().action());
            assertTrue(AuditChain.firstViolation(chain).isEmpty());

            // The code is spent once, whichever endpoint the second presenter chooses.
            assertFalse(ports.useCase.register("cc33", KEY, "1.0.0", now).isPresent());
            assertEquals(1, ports.agents.listRunners(TenantId.STANDALONE).size());
        }
    }

    @Test
    void anAgentAndARunnerMayNotShareANameWithinTheTenant(@TempDir Path dir) {
        try (SqliteFixture fixture = new SqliteFixture(dir.resolve("runner-name.db"))) {
            Ports ports = new Ports(fixture);
            // The agent side is a plain row: the name uniqueness is the index on the table both kinds share.
            ports.agents.save(new AgentRecord(
                    new AgentId(AgentId.random().value()),
                    TenantId.STANDALONE,
                    "build-01",
                    KEY,
                    "1.0.0",
                    now,
                    now,
                    null));
            ports.codes.save(
                    new EnrollmentRecord("dd44", TenantId.STANDALONE, "build-01", "admin", now.plusSeconds(300), null));

            var thrown = Assertions.assertThrows(
                    AgentNameAlreadyTakenException.class,
                    () -> ports.useCase.register("dd44", OTHER_KEY, "1.0.0", now));
            assertNull(
                    ports.codes.find("dd44").orElseThrow().redeemedAt(),
                    "a rolled back runner enrollment must not burn the code");
            assertEquals(1, ports.agents.list(TenantId.STANDALONE).size());
            assertEquals(0, ports.agents.listRunners(TenantId.STANDALONE).size());
        }
    }

    private static final class Ports {
        final JdbcEnrollmentCodeStore codes;
        final JdbcAgentStore agents;
        final JdbcAuditRecorder audit;
        final RegisterRunnerUseCase useCase;

        Ports(SqliteFixture fixture) {
            this.codes = new JdbcEnrollmentCodeStore(fixture.jdbc());
            this.agents = new JdbcAgentStore(fixture.jdbc());
            this.audit = new JdbcAuditRecorder(fixture.jdbc(), DatabaseVendor.SQLITE);
            this.useCase = new RegisterRunnerUseCase(
                    codes, agents, audit, new SpringUnitOfWork(new DataSourceTransactionManager(fixture.dataSource())));
        }
    }
}
