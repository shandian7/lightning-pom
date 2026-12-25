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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.observation.AuditGapCounter;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.protocol.SwarmClusterActionArgs;
import com.lightningpom.protocol.SwarmServiceAction;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * The Swarm cluster writes: one verb per action, owner-only, and the token never reaches the chain.
 *
 * <p>The verb table is written out rather than read from {@code verb()}: comparing the function under test
 * with itself would pass while INIT and JOIN were swapped. The join token is checked the same way - a detail
 * that carried it would be a second copy of a credential.
 */
class ChangeSwarmClusterUseCaseTest {

    private static final TenantId TENANT = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000c1"));
    private static final AgentId AGENT = new AgentId(UUID.fromString("00000000-0000-0000-0000-0000000000c2"));
    private static final Instant NOW = Instant.ofEpochMilli(1_700_000_200_000L);
    private static final Principal OWNER = new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OWNER));
    private static final Principal OPERATOR =
            new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OPERATOR));

    private static final Map<SwarmServiceAction, String> EXPECTED_VERBS = Map.of(
            SwarmServiceAction.INIT, "docker.swarm.init",
            SwarmServiceAction.JOIN, "docker.swarm.join",
            SwarmServiceAction.LEAVE, "docker.swarm.leave",
            SwarmServiceAction.REMOVE_NODE, "docker.swarm.node.remove",
            SwarmServiceAction.UPDATE_NODE, "docker.swarm.node.update");

    @Test
    void everyClusterActionWritesItsOwnVerbAndReachesTheEngineOnce() {
        for (SwarmServiceAction action : SwarmServiceAction.values()) {
            if (!action.isCluster()) {
                continue;
            }
            RecordingAudit audit = new RecordingAudit();
            RecordingGateway gateway = new RecordingGateway();
            ChangeSwarmClusterUseCase useCase =
                    new ChangeSwarmClusterUseCase(new Agents(), gateway, audit, NoTransactionUnitOfWork.INSTANCE);

            SwarmClusterActionArgs args = args(action);
            useCase.change(OWNER, TENANT, AGENT, action, args, NOW);

            assertEquals(1, audit.events.size(), action + " writes one event");
            AuditEvent event = audit.events.getFirst();
            assertEquals(EXPECTED_VERBS.get(action), event.action());
            assertEquals("agent/" + AGENT, event.target());
            assertEquals(1, gateway.calls, "the engine was asked exactly once");
            assertEquals(action, gateway.action);
            assertEquals(args, gateway.args);
        }
    }

    @Test
    void theJoinTokenIsNeverChainContent() {
        RecordingAudit audit = new RecordingAudit();
        ChangeSwarmClusterUseCase useCase = new ChangeSwarmClusterUseCase(
                new Agents(), new RecordingGateway(), audit, NoTransactionUnitOfWork.INSTANCE);

        useCase.change(
                OWNER,
                TENANT,
                AGENT,
                SwarmServiceAction.JOIN,
                SwarmClusterActionArgs.join(List.of("10.0.0.2:2377"), "SWMTKN-1-secret", null, null, true),
                NOW);

        String detail = audit.events.getFirst().detail();
        assertFalse(detail.contains("SWMTKN"), "the token is a credential, not chain content: " + detail);
        assertEquals("1", valueOf(detail, "count"));
    }

    @Test
    void aNodeUpdateNamesTheNodeAndTheFieldsThatChanged() {
        RecordingAudit audit = new RecordingAudit();
        ChangeSwarmClusterUseCase useCase = new ChangeSwarmClusterUseCase(
                new Agents(), new RecordingGateway(), audit, NoTransactionUnitOfWork.INSTANCE);

        useCase.change(
                OWNER,
                TENANT,
                AGENT,
                SwarmServiceAction.UPDATE_NODE,
                SwarmClusterActionArgs.updateNode("node-1", "DRAIN", "WORKER"),
                NOW);

        String detail = audit.events.getFirst().detail();
        assertEquals("node-1", valueOf(detail, "node"));
        assertEquals("DRAIN", valueOf(detail, "availability"));
        assertEquals("WORKER", valueOf(detail, "role"));
    }

    @Test
    void anOperatorCannotChangeTheClusterAndNothingReachesTheEngine() {
        RecordingGateway gateway = new RecordingGateway();
        ChangeSwarmClusterUseCase useCase = new ChangeSwarmClusterUseCase(
                new Agents(), gateway, new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);

        assertThrows(
                AuthorizationException.class,
                () -> useCase.change(
                        OPERATOR, TENANT, AGENT, SwarmServiceAction.INIT, args(SwarmServiceAction.INIT), NOW));
        assertEquals(0, gateway.calls, "the cluster lifecycle is owner-only");
    }

    @Test
    void anUnknownMachineIsRefusedBeforeTheEngine() {
        RecordingGateway gateway = new RecordingGateway();
        ChangeSwarmClusterUseCase useCase = new ChangeSwarmClusterUseCase(
                new Agents(), gateway, new RecordingAudit(), NoTransactionUnitOfWork.INSTANCE);

        assertThrows(
                RuntimeException.class,
                () -> useCase.change(
                        OWNER,
                        TENANT,
                        new AgentId(UUID.randomUUID()),
                        SwarmServiceAction.INIT,
                        args(SwarmServiceAction.INIT),
                        NOW));
        assertEquals(0, gateway.calls);
    }

    @Test
    void anAppendFailureStillLeavesTheClusterChangedAndCountsTheGap() {
        RecordingAudit audit = new RecordingAudit();
        AuditGapCounter gaps = new AuditGapCounter();
        UnitOfWork broken = new UnitOfWork() {
            @Override
            public <T> T run(Supplier<T> work) {
                throw new IllegalStateException("the chain is down");
            }
        };
        RecordingGateway gateway = new RecordingGateway();
        ChangeSwarmClusterUseCase useCase = new ChangeSwarmClusterUseCase(new Agents(), gateway, audit, broken, gaps);

        useCase.change(OWNER, TENANT, AGENT, SwarmServiceAction.LEAVE, args(SwarmServiceAction.LEAVE), NOW);

        assertEquals(1, gateway.calls, "the engine already left; the loss is the chain row");
        assertEquals(1, gaps.count());
        assertTrue(audit.events.isEmpty());
    }

    private static SwarmClusterActionArgs args(SwarmServiceAction action) {
        return switch (action) {
            case INIT -> SwarmClusterActionArgs.init("10.0.0.1:2377", null, false, true);
            case JOIN -> SwarmClusterActionArgs.join(List.of("10.0.0.2:2377"), "SWMTKN-1-abc", null, null, true);
            case LEAVE -> SwarmClusterActionArgs.leave("swarm-1", true);
            case REMOVE_NODE -> SwarmClusterActionArgs.removeNode("node-1", "node-1");
            case UPDATE_NODE -> SwarmClusterActionArgs.updateNode("node-1", "DRAIN", null);
            default -> throw new IllegalArgumentException("not a cluster action: " + action);
        };
    }

    private static String valueOf(String detail, String key) {
        for (String pair : detail.split(" ")) {
            int split = pair.indexOf('=');
            if (split > 0 && pair.substring(0, split).equals(key)) {
                return pair.substring(split + 1);
            }
        }
        throw new AssertionError("no " + key + " in detail: " + detail);
    }

    private static final class Agents extends StubAgentStore {
        Agents() {
            super(new AgentRecord(AGENT, TENANT, "edge-1", "00", "1.0", NOW, NOW, null));
        }
    }

    private static final class RecordingGateway extends StubDockerSwarmGateway {

        private int calls;
        private SwarmServiceAction action;
        private SwarmClusterActionArgs args;

        @Override
        public void changeCluster(AgentRecord agent, SwarmServiceAction action, SwarmClusterActionArgs args) {
            calls++;
            this.action = action;
            this.args = args;
        }
    }
}
