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
import com.lightningpom.core.usecase.ListDockerContainersUseCase;
import com.lightningpom.core.usecase.ListDockerImagesUseCase;
import com.lightningpom.core.usecase.ListDockerNetworksUseCase;
import com.lightningpom.core.usecase.ListDockerVolumesUseCase;
import com.lightningpom.protocol.DockerContainersResult;
import com.lightningpom.protocol.DockerImagesResult;
import com.lightningpom.protocol.DockerNetworksResult;
import com.lightningpom.protocol.DockerVolumesResult;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The four read-only Docker surfaces: one machine's containers, images, networks and volumes.
 *
 * <p>The listing is the gateway's answer untouched, including the truncation flag - the operator has to be
 * able to tell "the engine runs five" from "the frame could only carry five". The scope is the machine
 * lookup every other Docker entry point shares, so an unknown id, a revoked row and a runner row each answer
 * their own refusal before the gateway is asked.
 */
class DockerReadUseCasesTest {

    private static final TenantId TENANT = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000f2"));
    private static final Instant NOW = Instant.parse("2026-11-16T10:00:00Z");
    private static final Principal OPERATOR = new Principal("operator-1", TENANT, Set.of(Role.OPERATOR));
    private static final Principal OBSERVER = new Principal("observer-1", TENANT, Set.of(Role.OBSERVER));
    private static final AgentId AGENT = AgentId.random();

    private final Agents agents = new Agents(agent(SubjectKind.AGENT, null));
    private final Gateway gateway = new Gateway();

    @Test
    void theFourListsReturnWhatTheEngineAnsweredAndSayWhetherItWasCut() {
        assertEquals(
                "web",
                new ListDockerContainersUseCase(agents, gateway)
                        .list(OPERATOR, TENANT, AGENT)
                        .items()
                        .getFirst()
                        .name());
        assertEquals(
                "nginx:1.27",
                new ListDockerImagesUseCase(agents, gateway)
                        .list(OPERATOR, TENANT, AGENT)
                        .items()
                        .getFirst()
                        .repoTags()
                        .getFirst());
        assertEquals(
                "bridge",
                new ListDockerNetworksUseCase(agents, gateway)
                        .list(OPERATOR, TENANT, AGENT)
                        .items()
                        .getFirst()
                        .name());
        assertEquals(
                "app-data",
                new ListDockerVolumesUseCase(agents, gateway)
                        .list(OPERATOR, TENANT, AGENT)
                        .items()
                        .getFirst()
                        .name());
        assertTrue(new ListDockerVolumesUseCase(agents, gateway)
                .list(OPERATOR, TENANT, AGENT)
                .truncated());
        assertEquals(5, gateway.calls, "the volumes read ran twice: once for the row, once for the flag");
    }

    @Test
    void anUnknownMachineIsRefusedBeforeTheGatewayIsAsked() {
        assertThrows(
                AgentUnreachableException.class,
                () -> new ListDockerContainersUseCase(agents, gateway).list(OPERATOR, TENANT, AgentId.random()));
        assertEquals(0, gateway.calls);
    }

    @Test
    void aRevokedMachineAndARunnerRowAreRefused() {
        agents.replace(agent(SubjectKind.AGENT, NOW));
        assertThrows(
                AgentUnreachableException.class,
                () -> new ListDockerImagesUseCase(agents, gateway).list(OPERATOR, TENANT, AGENT));

        agents.replace(agent(SubjectKind.RUNNER, null));
        assertThrows(
                AgentNotDispatchableException.class,
                () -> new ListDockerNetworksUseCase(agents, gateway).list(OPERATOR, TENANT, AGENT));
    }

    @Test
    void theObserverCannotReadWhatIsRunningOnACustomerMachine() {
        assertThrows(
                AuthorizationException.class,
                () -> new ListDockerVolumesUseCase(agents, gateway).list(OBSERVER, TENANT, AGENT));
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

    private static final class Gateway extends StubDockerGateway {

        private int calls;

        @Override
        public DockerListing<DockerContainersResult.Container> containers(AgentRecord agent) {
            calls++;
            return DockerListing.complete(List.of(
                    new DockerContainersResult.Container("c1", "web", "nginx:1.27", "running", "Up 2 minutes")));
        }

        @Override
        public DockerListing<DockerImagesResult.Image> images(AgentRecord agent) {
            calls++;
            return DockerListing.complete(
                    List.of(new DockerImagesResult.Image("i1", List.of("nginx:1.27"), 187_000_000L, 1_700_000_000L)));
        }

        @Override
        public DockerListing<DockerNetworksResult.Network> networks(AgentRecord agent) {
            calls++;
            return DockerListing.complete(List.of(new DockerNetworksResult.Network("n1", "bridge", "bridge", "local")));
        }

        @Override
        public DockerListing<DockerVolumesResult.Volume> volumes(AgentRecord agent) {
            calls++;
            return new DockerListing<>(
                    List.of(new DockerVolumesResult.Volume("app-data", "local", "/var/lib/docker/volumes/app-data")),
                    true);
        }
    }
}
