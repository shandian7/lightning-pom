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
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.port.DockerLogListener;
import com.lightningpom.core.port.DockerLogStream;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.protocol.DockerLogCloseReason;
import com.lightningpom.protocol.SwarmLogTarget;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Opening one service's or task's log stream: the read permission, the request bounds and the machine lookup.
 *
 * <p>The listener is a stub here; what this layer owns is that the target and its id reach the gateway unchanged
 * and that a caller who may not read Docker never makes the machine open a stream.
 */
class OpenSwarmLogsUseCaseTest {

    private static final TenantId TENANT = new TenantId(UUID.fromString("00000000-0000-0000-0000-0000000000b1"));
    private static final AgentId AGENT = new AgentId(UUID.fromString("00000000-0000-0000-0000-0000000000b2"));
    private static final Instant NOW = Instant.ofEpochMilli(1_700_000_300_000L);
    private static final Principal OPERATOR =
            new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OPERATOR));
    private static final Principal OBSERVER =
            new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OBSERVER));

    private final Gateway gateway = new Gateway();

    @Test
    void theTargetAndItsBoundsReachTheGatewayUnchanged() {
        OpenSwarmLogsUseCase useCase = new OpenSwarmLogsUseCase(new Agents(), gateway);

        DockerLogStream stream =
                useCase.open(OPERATOR, TENANT, AGENT, SwarmLogTarget.SERVICE, "svc-1", 25, true, new Listening());

        assertEquals("SERVICE", gateway.target);
        assertEquals("svc-1", gateway.targetId);
        assertEquals(25, gateway.tail);
        assertEquals(true, gateway.follow);
        assertEquals(1, gateway.calls);
        stream.close();
    }

    @Test
    void aTaskTargetIsItsOwnRequest() {
        OpenSwarmLogsUseCase useCase = new OpenSwarmLogsUseCase(new Agents(), gateway);
        useCase.open(OPERATOR, TENANT, AGENT, SwarmLogTarget.TASK, "task-1", 5, false, new Listening());
        assertEquals("TASK", gateway.target);
        assertEquals("task-1", gateway.targetId);
        assertEquals(false, gateway.follow);
    }

    @Test
    void aBadIdOrTailIsRefusedBeforeTheMachineIsAsked() {
        OpenSwarmLogsUseCase useCase = new OpenSwarmLogsUseCase(new Agents(), gateway);

        assertThrows(
                IllegalArgumentException.class,
                () -> useCase.open(
                        OPERATOR, TENANT, AGENT, SwarmLogTarget.SERVICE, "../svc", 5, false, new Listening()));
        assertThrows(
                IllegalArgumentException.class,
                () -> useCase.open(
                        OPERATOR, TENANT, AGENT, SwarmLogTarget.SERVICE, "svc-1", 0, false, new Listening()));
        assertThrows(
                IllegalArgumentException.class,
                () -> useCase.open(
                        OPERATOR, TENANT, AGENT, SwarmLogTarget.TASK, "task-1", 1001, false, new Listening()));
        assertEquals(0, gateway.calls, "no stream was opened for a request the record refuses");
    }

    @Test
    void anObserverMayNotReadAndNothingIsAsked() {
        OpenSwarmLogsUseCase useCase = new OpenSwarmLogsUseCase(new Agents(), gateway);
        assertThrows(
                AuthorizationException.class,
                () -> useCase.open(
                        OBSERVER, TENANT, AGENT, SwarmLogTarget.SERVICE, "svc-1", 5, false, new Listening()));
        assertEquals(0, gateway.calls);
    }

    @Test
    void anUnknownMachineIsRefusedBeforeTheGateway() {
        OpenSwarmLogsUseCase useCase = new OpenSwarmLogsUseCase(new Agents(), gateway);
        assertThrows(
                RuntimeException.class,
                () -> useCase.open(
                        OPERATOR,
                        TENANT,
                        new AgentId(UUID.randomUUID()),
                        SwarmLogTarget.SERVICE,
                        "svc-1",
                        5,
                        false,
                        new Listening()));
        assertEquals(0, gateway.calls);
    }

    /** A listener that ignores everything: this test asserts the request, not the delivery. */
    private static final class Listening implements DockerLogListener {
        @Override
        public void chunk(String text) {}

        @Override
        public void closed(DockerLogCloseReason reason) {}

        @Override
        public void failed(String reason) {}
    }

    private static final class Agents extends StubAgentStore {
        Agents() {
            super(new AgentRecord(AGENT, TENANT, "edge-1", "00", "1.0", NOW, NOW, null));
        }
    }

    private static final class Gateway extends StubDockerSwarmGateway {

        private int calls;
        private String target;
        private String targetId;
        private int tail;
        private boolean follow;

        @Override
        public DockerLogStream openLogs(
                AgentRecord agent,
                SwarmLogTarget target,
                String targetId,
                int tail,
                boolean follow,
                DockerLogListener listener) {
            calls++;
            this.target = target.name();
            this.targetId = targetId;
            this.tail = tail;
            this.follow = follow;
            return new DockerLogStream() {
                @Override
                public void close() {}
            };
        }
    }
}
