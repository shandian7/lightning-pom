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
package com.lightningpom.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.protocol.CommandExecutionSpec;
import com.lightningpom.protocol.CommandResult;
import java.time.Instant;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * The abort ask and its chain row. The gateway is asked first - a refusal must leave the chain untouched -
 * and the ask cannot be recalled if the append then rolls back, so the outcome still returns and the loss
 * keeps the shared evidence: one tick of {@link AuditGapCounter}, the only trace the chain check cannot see.
 */
class AbortCommandUseCaseTest {

    private static final Instant NOW = Instant.parse("2026-11-14T10:00:00Z");
    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final AgentId AGENT = AgentId.random();
    private static final String COMMAND_ID = "c-abort";

    @Test
    void aSentAbortIsRecordedWithWhoAskedAndWhy() {
        RecordingAudit audit = new RecordingAudit();
        FixedGateway gateway = new FixedGateway();
        AbortCommandUseCase useCase =
                new AbortCommandUseCase(new FixedAgentStore(), gateway, audit, NoTransactionUnitOfWork.INSTANCE);

        CommandGateway.AbortOutcome outcome = useCase.abort(operator(), TENANT, AGENT, COMMAND_ID, "stale deploy", NOW);

        assertEquals(CommandGateway.AbortOutcome.SENT, outcome);
        assertEquals(1, audit.events.size());
        AuditEvent event = audit.events.getFirst();
        assertEquals("command.abort", event.action());
        assertEquals("agent/" + AGENT, event.target());
        assertTrue(
                event.detail()
                        .contains(
                                "commandId=" + COMMAND_ID + " outcome=SENT actor=operator-1 reason=stale" + " deploy"),
                event.detail());
    }

    @Test
    void aBlankReasonIsRecordedAsNoReasonGiven() {
        RecordingAudit audit = new RecordingAudit();
        AbortCommandUseCase useCase = new AbortCommandUseCase(
                new FixedAgentStore(), new FixedGateway(), audit, NoTransactionUnitOfWork.INSTANCE);

        useCase.abort(operator(), TENANT, AGENT, COMMAND_ID, "  ", NOW);

        assertTrue(
                audit.events.getFirst().detail().endsWith("reason=no reason given"),
                audit.events.getFirst().detail());
    }

    @Test
    void aRolledBackAppendReturnsTheOutcomeAndTicksTheGapCounter() {
        RecordingAudit audit = new RecordingAudit();
        AuditGapCounter gaps = new AuditGapCounter();
        AbortCommandUseCase failing =
                new AbortCommandUseCase(new FixedAgentStore(), new FixedGateway(), audit, broken(), gaps);

        CommandGateway.AbortOutcome outcome = failing.abort(operator(), TENANT, AGENT, COMMAND_ID, "stale", NOW);

        assertEquals(
                CommandGateway.AbortOutcome.SENT,
                outcome,
                "the instruction was filed with the agent; hiding the answer does not unfile it");
        assertTrue(audit.events.isEmpty(), "the transaction rolled the chain row back");
        assertEquals(1L, gaps.count(), "a gap the chain check reports as zero still has to be countable");
    }

    private static Principal operator() {
        return new Principal("operator-1", TENANT, Set.of(Role.OPERATOR));
    }

    private static UnitOfWork broken() {
        return new UnitOfWork() {
            @Override
            public <T> T run(Supplier<T> work) {
                throw new IllegalStateException("the database is gone");
            }
        };
    }

    private static final class FixedAgentStore extends StubAgentStore {
        FixedAgentStore() {
            super(new AgentRecord(AGENT, TENANT, "edge-1", "00", "1.0", NOW, NOW, null));
        }
    }

    private static final class FixedGateway implements CommandGateway {

        @Override
        public AbortOutcome abort(AgentRecord agent, String commandId, String reason, Instant at) {
            return AbortOutcome.SENT;
        }

        @Override
        public CommandResult dispatch(AgentRecord agent, CommandExecutionSpec spec) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void disconnect(AgentId agent, String reason) {}
    }
}
