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
package com.lightningpom.gateway.controlplane.application;

import static com.lightningpom.core.port.AgentSessionRegistry.Route;
import static com.lightningpom.core.port.AgentSessionRegistry.SessionState;
import static com.lightningpom.core.port.AgentSessionTaskStore.FailureKind;
import static com.lightningpom.core.port.AgentSessionTaskStore.State;
import static com.lightningpom.core.port.AgentSessionTaskStore.Task;
import static com.lightningpom.core.port.AgentSessionTaskStore.TaskMetadata;
import static com.lightningpom.core.port.AgentSessionTaskStore.Type;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.port.AgentPolicyUnsupportedException;
import com.lightningpom.core.port.AgentSessionRegistry;
import com.lightningpom.core.port.AgentSessionTaskCipher;
import com.lightningpom.core.port.AgentSessionTaskStore;
import com.lightningpom.core.port.CommandRefusedException;
import com.lightningpom.gateway.controlplane.session.AgentSessionHandler;
import com.lightningpom.gateway.controlplane.session.ClusteredCommandGateway;
import com.lightningpom.gateway.controlplane.session.WebSocketCommandGateway;
import com.lightningpom.protocol.CommandResult;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class AgentSessionTaskDispatcherTest {

    private static final Instant NOW = Instant.parse("2026-11-25T00:00:00Z");

    @Test
    void theOwnerRunsAClaimedDispatchAndStoresAnEncryptedResult() {
        Fixture fixture = new Fixture();
        try (fixture) {
            fixture.dispatcher.tick(NOW);

            await().atMost(Duration.ofSeconds(5))
                    .untilAsserted(
                            () -> verify(fixture.tasks).succeed(eq(fixture.task.id()), eq("owner-b"), any(), eq(NOW)));
            verify(fixture.tasks, never()).fail(any(), any(), any(), any());
        }
    }

    @Test
    void aStaleGenerationFailsClosedInsteadOfSending() {
        Fixture fixture = new Fixture();
        when(fixture.registry.findActive(fixture.agent.tenant(), fixture.agent.id(), NOW))
                .thenReturn(Optional.empty());
        try (fixture) {
            fixture.dispatcher.tick(NOW);

            await().atMost(Duration.ofSeconds(5))
                    .untilAsserted(() -> verify(fixture.tasks)
                            .fail(eq(fixture.task.id()), eq("owner-b"), eq(FailureKind.AGENT_UNREACHABLE), eq(NOW)));
            verify(fixture.local, never()).dispatch(any(), any());
        }
    }

    /**
     * A machine's refusal is the answer, not a timeout: the owner writes it down with its own kind and the
     * sealed code/field/reason, so the origin can rebuild the exception the local path throws. Before this the
     * exception escaped, the row stayed LEASED, and the origin's shorter wait recorded a timeout.
     */
    @Test
    void aRefusedDispatchKeepsTheMachinesAnswerInsteadOfTimingOut() {
        Fixture fixture = new Fixture();
        when(fixture.local.dispatch(eq(fixture.agent), any()))
                .thenThrow(new CommandRefusedException(
                        "c-1", "EXEC_ENV_INVALID", "LD_PRELOAD", "a name the peer may not set"));
        try (fixture) {
            fixture.dispatcher.tick(NOW);

            await().atMost(Duration.ofSeconds(5))
                    .untilAsserted(() -> verify(fixture.tasks)
                            .fail(eq(fixture.task.id()), eq("owner-b"), eq(FailureKind.REFUSED), any(), eq(NOW)));
            verify(fixture.tasks, never())
                    .fail(eq(fixture.task.id()), eq("owner-b"), eq(FailureKind.COMMAND_TIMED_OUT), any());
        }
    }

    @Test
    void aPolicyUnsupportedDispatchIsNamedAsSuch() {
        Fixture fixture = new Fixture();
        when(fixture.local.dispatch(eq(fixture.agent), any())).thenThrow(new AgentPolicyUnsupportedException("remote"));
        try (fixture) {
            fixture.dispatcher.tick(NOW);

            await().atMost(Duration.ofSeconds(5))
                    .untilAsserted(() -> verify(fixture.tasks)
                            .fail(eq(fixture.task.id()), eq("owner-b"), eq(FailureKind.POLICY_UNSUPPORTED), eq(NOW)));
        }
    }

    /**
     * The claim budget is a skip, not a queue: with the single permit taken by a blocked dispatch, the next pass
     * must return without claiming another task. Wrapping in {@code ContextSnapshot} must not change that - the
     * context half carries no throttle of its own.
     */
    @Test
    void anExhaustedClaimBudgetSkipsTheRoundInsteadOfQueueing() throws Exception {
        AgentSessionTaskStore tasks = mock(AgentSessionTaskStore.class);
        AgentSessionRegistry registry = mock(AgentSessionRegistry.class);
        AgentStore agents = mock(AgentStore.class);
        WebSocketCommandGateway local = mock(WebSocketCommandGateway.class);
        ClusteredCommandGateway origin = mock(ClusteredCommandGateway.class);
        AgentSessionHandler sessions = mock(AgentSessionHandler.class);
        AgentSessionTaskCipher cipher = new AgentSessionTaskCipher() {
            @Override
            public SealedSecret seal(TaskMetadata metadata, String plaintext) {
                return new SealedSecret("v1:" + plaintext, 1);
            }

            @Override
            public String open(TaskMetadata metadata, SealedSecret sealed) {
                return sealed.ciphertext().substring(3);
            }
        };
        AgentRecord agent =
                new AgentRecord(AgentId.random(), TenantId.STANDALONE, "remote", "key", "1.0.0", NOW, NOW, null);
        Task first = dispatchedTask(cipher, agent, UUID.randomUUID());
        Task second = dispatchedTask(cipher, agent, UUID.randomUUID());

        when(tasks.dueForOwner("owner-b", NOW, 8)).thenReturn(List.of(first));
        when(tasks.dueForOwner("owner-b", NOW.plusSeconds(1), 8)).thenReturn(List.of(second));
        when(tasks.claim(eq(first.id()), eq("owner-b"), any(), any())).thenReturn(true);
        when(registry.findActive(agent.tenant(), agent.id(), NOW))
                .thenReturn(Optional.of(new Route(
                        agent.tenant(),
                        agent.id(),
                        "session-1",
                        "owner-b",
                        1,
                        0,
                        SessionState.ACTIVE,
                        NOW.plusSeconds(60))));
        when(agents.findById(agent.tenant(), agent.id())).thenReturn(Optional.of(agent));
        CountDownLatch enteredDispatch = new CountDownLatch(1);
        CountDownLatch releaseDispatch = new CountDownLatch(1);
        when(local.dispatch(eq(agent), any())).thenAnswer(invocation -> {
            enteredDispatch.countDown();
            releaseDispatch.await(5, TimeUnit.SECONDS);
            return new CommandResult(
                    "c-1", 0, CommandResult.EMPTY_SHA256, 0, CommandResult.EMPTY_SHA256, 0, false, false, false);
        });

        AgentSessionTaskDispatcher dispatcher = new AgentSessionTaskDispatcher(
                tasks,
                registry,
                cipher,
                agents,
                sessions,
                local,
                origin,
                Clock.fixed(NOW, Clock.systemUTC().getZone()),
                "owner-b",
                8,
                1,
                30_000,
                86_400_000);
        try {
            dispatcher.tick(NOW);
            assertTrue(enteredDispatch.await(5, TimeUnit.SECONDS));
            dispatcher.tick(NOW.plusSeconds(1));
            verify(tasks, never()).claim(eq(second.id()), any(), any(), any());
        } finally {
            releaseDispatch.countDown();
            dispatcher.close();
        }
    }

    private static Task dispatchedTask(AgentSessionTaskCipher cipher, AgentRecord agent, UUID id) {
        TaskMetadata metadata = new TaskMetadata(id, agent.tenant(), agent.id(), Type.DISPATCH, "session-1", 1);
        SealedSecret payload = cipher.seal(
                metadata,
                "{\"commandId\":\"c-1\",\"argv\":[\"true\"],"
                        + "\"workingDirectory\":null,\"timeoutMillis\":5000,\"environment\":{}}");
        return new Task(
                id,
                agent.tenant(),
                agent.id(),
                Type.DISPATCH,
                "owner-a",
                "owner-b",
                "session-1",
                1,
                State.PENDING,
                100,
                payload,
                null,
                null,
                NOW,
                NOW,
                null,
                null);
    }

    private static final class Fixture implements AutoCloseable {
        private final AgentSessionTaskStore tasks = mock(AgentSessionTaskStore.class);
        private final AgentSessionRegistry registry = mock(AgentSessionRegistry.class);
        private final AgentStore agents = mock(AgentStore.class);
        private final AgentSessionHandler sessions = mock(AgentSessionHandler.class);
        private final WebSocketCommandGateway local = mock(WebSocketCommandGateway.class);
        private final ClusteredCommandGateway origin = mock(ClusteredCommandGateway.class);
        private final AgentSessionTaskCipher cipher = new AgentSessionTaskCipher() {
            @Override
            public SealedSecret seal(TaskMetadata metadata, String plaintext) {
                return new SealedSecret("v1:" + plaintext, 1);
            }

            @Override
            public String open(TaskMetadata metadata, SealedSecret sealed) {
                return sealed.ciphertext().substring(3);
            }
        };
        private final AgentRecord agent =
                new AgentRecord(AgentId.random(), TenantId.STANDALONE, "remote", "key", "1.0.0", NOW, NOW, null);
        private final Task task;
        private final AgentSessionTaskDispatcher dispatcher;

        private Fixture() {
            UUID id = UUID.randomUUID();
            TaskMetadata metadata = new TaskMetadata(id, agent.tenant(), agent.id(), Type.DISPATCH, "session-1", 1);
            SealedSecret payload = cipher.seal(
                    metadata,
                    "{\"commandId\":\"c-1\",\"argv\":[\"true\"],"
                            + "\"workingDirectory\":null,\"timeoutMillis\":5000,\"environment\":{}}");
            task = new Task(
                    id,
                    agent.tenant(),
                    agent.id(),
                    Type.DISPATCH,
                    "owner-a",
                    "owner-b",
                    "session-1",
                    1,
                    State.PENDING,
                    100,
                    payload,
                    null,
                    null,
                    NOW,
                    NOW,
                    null,
                    null);
            when(tasks.dueForOwner("owner-b", NOW, 8)).thenReturn(List.of(task));
            when(tasks.claim(eq(task.id()), eq("owner-b"), eq(NOW), any())).thenReturn(true);
            when(registry.findActive(agent.tenant(), agent.id(), NOW))
                    .thenReturn(Optional.of(new Route(
                            agent.tenant(),
                            agent.id(),
                            "session-1",
                            "owner-b",
                            1,
                            0,
                            SessionState.ACTIVE,
                            NOW.plusSeconds(60))));
            when(agents.findById(agent.tenant(), agent.id())).thenReturn(Optional.of(agent));
            when(local.dispatch(eq(agent), any()))
                    .thenReturn(new CommandResult(
                            "c-1",
                            0,
                            CommandResult.EMPTY_SHA256,
                            0,
                            CommandResult.EMPTY_SHA256,
                            0,
                            false,
                            false,
                            false));
            dispatcher = new AgentSessionTaskDispatcher(
                    tasks,
                    registry,
                    cipher,
                    agents,
                    sessions,
                    local,
                    origin,
                    Clock.fixed(NOW, Clock.systemUTC().getZone()),
                    "owner-b",
                    8,
                    2,
                    30_000,
                    86_400_000);
        }

        @Override
        public void close() {
            dispatcher.close();
        }
    }
}
