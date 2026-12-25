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
package com.lightningpom.asset.core.usecase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.port.AgentNotDispatchableException;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.DockerListing;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.usecase.ListSwarmNodesUseCase;
import com.lightningpom.core.usecase.ListSwarmServicesUseCase;
import com.lightningpom.core.usecase.ListSwarmTasksUseCase;
import com.lightningpom.protocol.SwarmNodesResult;
import com.lightningpom.protocol.SwarmServicesResult;
import com.lightningpom.protocol.SwarmTasksResult;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The three Swarm read surfaces: one machine's nodes, services and tasks.
 *
 * <p>The listing is the gateway's answer untouched, including the truncation flag - the operator has to be
 * able to tell "the cluster runs two services" from "the frame could only carry two". The scope is the machine
 * lookup every other Docker entry point shares, so an unknown id, a revoked row and a runner row each answer
 * their own refusal before the gateway is asked.
 *
 * <p>The action is the Docker one, so an observer is refused here exactly as it is refused for a container
 * list: a node list is the same read of the same machine's runtime.
 */
class ListSwarmUseCasesTest {

    private static final TenantId TENANT = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000f3"));
    private static final Instant NOW = Instant.parse("2026-11-16T10:00:00Z");
    private static final Principal OPERATOR = new Principal("operator-1", TENANT, Set.of(Role.OPERATOR));
    private static final Principal OBSERVER = new Principal("observer-1", TENANT, Set.of(Role.OBSERVER));
    private static final AgentId AGENT = AgentId.random();

    private final Agents agents = new Agents(agent(SubjectKind.AGENT, null));
    private final Gateway gateway = new Gateway();

    @Test
    void theThreeListsReturnWhatTheEngineAnsweredAndSayWhetherItWasCut() {
        assertEquals(
                "edge-1",
                new ListSwarmNodesUseCase(agents, gateway)
                        .list(OPERATOR, TENANT, AGENT)
                        .items()
                        .getFirst()
                        .name());
        assertEquals(
                "nginx:1.27",
                new ListSwarmServicesUseCase(agents, gateway)
                        .list(OPERATOR, TENANT, AGENT)
                        .items()
                        .getFirst()
                        .image());
        assertEquals(
                "web.1",
                new ListSwarmTasksUseCase(agents, gateway)
                        .list(OPERATOR, TENANT, AGENT)
                        .items()
                        .getFirst()
                        .name());
        assertTrue(new ListSwarmTasksUseCase(agents, gateway)
                .list(OPERATOR, TENANT, AGENT)
                .truncated());
        assertEquals(4, gateway.calls, "the tasks read ran twice: once for the row, once for the flag");
    }

    @Test
    void anUnknownMachineIsRefusedBeforeTheGatewayIsAsked() {
        assertThrows(
                AgentUnreachableException.class,
                () -> new ListSwarmNodesUseCase(agents, gateway).list(OPERATOR, TENANT, AgentId.random()));
        assertEquals(0, gateway.calls);
    }

    @Test
    void aRevokedMachineAndARunnerRowAreRefused() {
        agents.replace(agent(SubjectKind.AGENT, NOW));
        assertThrows(
                AgentUnreachableException.class,
                () -> new ListSwarmServicesUseCase(agents, gateway).list(OPERATOR, TENANT, AGENT));

        agents.replace(agent(SubjectKind.RUNNER, null));
        assertThrows(
                AgentNotDispatchableException.class,
                () -> new ListSwarmTasksUseCase(agents, gateway).list(OPERATOR, TENANT, AGENT));
    }

    @Test
    void theObserverCannotReadTheCluster() {
        assertThrows(
                AuthorizationException.class,
                () -> new ListSwarmNodesUseCase(agents, gateway).list(OBSERVER, TENANT, AGENT));
        assertEquals(0, gateway.calls);
    }

    private static AgentRecord agent(SubjectKind kind, Instant revokedAt) {
        return new AgentRecord(AGENT, TENANT, "edge-1", "00", "1.0", NOW, NOW, revokedAt, kind);
    }

    private static final class Agents extends StubAgentStore {
        Agents(AgentRecord row) {
            super(row);
        }
    }

    /** A gateway that answers from fixed rows and counts which list was asked for. */
    private static final class Gateway extends StubDockerSwarmGateway {

        private int calls;

        @Override
        public DockerListing<SwarmNodesResult.Node> nodes(AgentRecord agent) {
            calls++;
            return new DockerListing<>(
                    List.of(new SwarmNodesResult.Node(
                            "node-1", "edge-1", "10.0.0.1:2377", "READY", "MANAGER", "ACTIVE")),
                    false);
        }

        @Override
        public DockerListing<SwarmServicesResult.Service> services(AgentRecord agent) {
            calls++;
            return new DockerListing<>(
                    List.of(new SwarmServicesResult.Service("svc-1", "web", "nginx:1.27", "REPLICATED", 3)), false);
        }

        @Override
        public DockerListing<SwarmTasksResult.Task> tasks(AgentRecord agent) {
            calls++;
            return new DockerListing<>(
                    List.of(new SwarmTasksResult.Task("task-1", "web.1", "svc-1", "node-1", "RUNNING", "RUNNING")),
                    true);
        }
    }
}
