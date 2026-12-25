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
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.port.AgentNotDispatchableException;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.protocol.CommandExecutionSpec;
import com.lightningpom.protocol.CommandResult;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The shared lookup every machine-facing entry point uses, checked where its two promises live: the refusal is the
 * same type and the same words as the eight copies it replaced, and the one caller that must read a revoked row
 * (revocation itself) still can.
 */
class AgentScopeTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant NOW = Instant.parse("2026-11-13T09:00:00Z");

    private final AgentId id = AgentId.random();
    private final Agents agents = new Agents();

    @Test
    void anActiveAgentIsReturnedAsTheStoreHasIt() {
        AgentRecord active = agents.add(id, "web-01", null);

        assertSame(active, AgentScope.requireActive(agents, TENANT, id));
    }

    /**
     * The third refusal, for the row V48 made possible: a runner is a real machine with a real session, so the
     * reachability refusals do not apply, and the lookup returns it - which is what revocation needs. But every
     * dispatch, file, terminal and Docker request through {@code requireActive} must stop here with a reason,
     * not travel to the session whose frame guard would answer NOT_SUPPORTED on the wire.
     */
    @Test
    void aRunnerRowIsReturnedByTheLookupButRefusedByRequireActive() {
        AgentRecord runner =
                new AgentRecord(id, TENANT, "build-01", "key-of-build-01", "1.0.0", NOW, NOW, null, SubjectKind.RUNNER);
        agents.save(runner);

        assertSame(runner, AgentScope.lookup(agents, TENANT, id), "the bookkeeping still reads the row");

        AgentNotDispatchableException refused =
                assertThrows(AgentNotDispatchableException.class, () -> AgentScope.requireActive(agents, TENANT, id));
        assertEquals(
                "agent build-01 is a runner runner, not a dispatchable machine",
                refused.getMessage(),
                "the answer names what the row is, not a protocol code");
    }

    /**
     * The first half of the pair: an id this tenant does not hold. The message is the one eight use cases used to
     * spell by hand, and sessions and clients match on it, so it is pinned literally.
     */
    @Test
    void anUnknownIdIsRefusedWithTheSameWordsEveryEntryPointUsed() {
        AgentUnreachableException unknown =
                assertThrows(AgentUnreachableException.class, () -> AgentScope.requireActive(agents, TENANT, id));

        assertEquals("no agent " + id + " for this tenant", unknown.getMessage());
    }

    /**
     * The second half: a revoked row. Revocation is a tombstone, not a deletion, so the id still resolves in the
     * store - the refusal has to come from the lookup, not from a missing row.
     */
    @Test
    void aRevokedAgentIsRefusedWithTheSameWordsEveryEntryPointUsed() {
        agents.add(id, "web-revoked", NOW);

        AgentUnreachableException revoked =
                assertThrows(AgentUnreachableException.class, () -> AgentScope.requireActive(agents, TENANT, id));

        assertEquals("agent web-revoked is revoked", revoked.getMessage());
    }

    /**
     * The exception: revocation must read the row it is about to tombstone, including one that is already revoked,
     * or its audit line cannot say {@code alreadyRevoked=true}.
     */
    @Test
    void theLookupItselfDoesNotRefuseARevokedRow() {
        AgentRecord revoked = agents.add(id, "web-revoked", NOW);

        assertTrue(AgentScope.lookup(agents, TENANT, id).isRevoked());
        assertEquals(revoked, AgentScope.lookup(agents, TENANT, id));
    }

    @Test
    void theLookupStillRefusesAnUnknownIdWithTheSameMessage() {
        AgentUnreachableException unknown =
                assertThrows(AgentUnreachableException.class, () -> AgentScope.lookup(agents, TENANT, id));

        assertEquals("no agent " + id + " for this tenant", unknown.getMessage());
    }

    /**
     * A witness through the real use case: revoking an agent that is already revoked is not refused, the row is
     * read (so {@code alreadyRevoked} is true) and the session is torn down again. If the lookup refused revoked
     * rows this fails before anything is recorded.
     */
    @Test
    void revokingAnAlreadyRevokedAgentRecordsWhatItFoundAndStillClosesTheSession() {
        agents.add(id, "web-gone", NOW.minusSeconds(60));
        RecordingGateway gateway = new RecordingGateway();
        RecordingAudit audit = new RecordingAudit();
        RevokeAgentUseCase revoke = new RevokeAgentUseCase(agents, gateway, audit, NoTransactionUnitOfWork.INSTANCE);

        revoke.revoke(owner(), TENANT, id, NOW);

        assertEquals(1, gateway.disconnected.size());
        assertEquals(1, audit.events.size());
        assertTrue(
                audit.events.getFirst().detail().contains("alreadyRevoked=true"),
                audit.events.getFirst().detail());
    }

    private Principal owner() {
        return new Principal("alice", TENANT, Set.of(Role.OWNER));
    }

    private static final class Agents extends StubAgentStore {
        AgentRecord add(AgentId id, String name, Instant revokedAt) {
            AgentRecord record = new AgentRecord(id, TENANT, name, "key-of-" + name, "1.0.0", NOW, NOW, revokedAt);
            add(record);
            return record;
        }
    }

    private static final class RecordingGateway implements CommandGateway {

        private final List<AgentId> disconnected = new ArrayList<>();

        @Override
        public CommandResult dispatch(AgentRecord agent, CommandExecutionSpec spec) {
            throw new UnsupportedOperationException("revocation does not dispatch");
        }

        @Override
        public AbortOutcome abort(AgentRecord agent, String commandId, String reason, Instant at) {
            throw new UnsupportedOperationException("revocation does not abort");
        }

        @Override
        public void disconnect(AgentId agent, String reason) {
            disconnected.add(agent);
        }
    }
}
