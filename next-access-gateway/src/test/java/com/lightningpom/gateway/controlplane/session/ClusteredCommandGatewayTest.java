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
package com.lightningpom.gateway.controlplane.session;

import static com.lightningpom.core.port.AgentSessionRegistry.Route;
import static com.lightningpom.core.port.AgentSessionRegistry.SessionState;
import static com.lightningpom.core.port.AgentSessionTaskStore.FailureKind;
import static com.lightningpom.core.port.AgentSessionTaskStore.NewTask;
import static com.lightningpom.core.port.AgentSessionTaskStore.State;
import static com.lightningpom.core.port.AgentSessionTaskStore.Task;
import static com.lightningpom.core.port.AgentSessionTaskStore.TaskMetadata;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.port.AgentPolicyUnsupportedException;
import com.lightningpom.core.port.AgentSessionRegistry;
import com.lightningpom.core.port.AgentSessionTaskCipher;
import com.lightningpom.core.port.AgentSessionTaskStore;
import com.lightningpom.core.port.CommandRefusedException;
import com.lightningpom.core.port.CommandTimedOutException;
import com.lightningpom.protocol.CommandExecutionSpec;
import com.lightningpom.protocol.CommandResult;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ClusteredCommandGatewayTest {

    private static final Instant NOW = Instant.parse("2026-11-25T00:00:00Z");

    @Test
    void aRemoteCommandTravelsThroughTheQueueAndCompletesAtTheOrigin() throws Exception {
        WebSocketCommandGateway local = mock(WebSocketCommandGateway.class);
        AgentSessionHandler sessions = mock(AgentSessionHandler.class);
        AgentSessionRegistry registry = mock(AgentSessionRegistry.class);
        AgentSessionTaskStore tasks = mock(AgentSessionTaskStore.class);
        AgentSessionTaskCipher cipher = plaintextCipher();
        ClusteredCommandGateway gateway = new ClusteredCommandGateway(
                local,
                sessions,
                registry,
                tasks,
                cipher,
                Clock.fixed(NOW, Clock.systemUTC().getZone()),
                "owner-a",
                8);
        AgentRecord agent = agent();
        CommandExecutionSpec command = spec("c-remote", "whoami");
        Route route = route(agent, "owner-b");
        when(registry.findActive(agent.tenant(), agent.id(), NOW)).thenReturn(java.util.Optional.of(route));
        CountDownLatch enqueued = new CountDownLatch(1);
        when(tasks.enqueue(any())).thenAnswer(call -> {
            enqueued.countDown();
            return ((NewTask) call.getArgument(0)).id();
        });

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            var answer = executor.submit(() -> gateway.dispatch(agent, command));
            assertTrue(enqueued.await(5, TimeUnit.SECONDS));
            ArgumentCaptor<NewTask> captured = ArgumentCaptor.forClass(NewTask.class);
            verify(tasks).enqueue(captured.capture());
            NewTask sent = captured.getValue();
            CommandResult result = new CommandResult(
                    command.commandId(),
                    0,
                    CommandResult.EMPTY_SHA256,
                    0,
                    CommandResult.EMPTY_SHA256,
                    0,
                    false,
                    false,
                    false);
            Task terminal = new Task(
                    sent.id(),
                    sent.tenant(),
                    sent.agent(),
                    sent.type(),
                    sent.originInstanceId(),
                    sent.targetInstanceId(),
                    sent.sessionId(),
                    sent.generation(),
                    State.SUCCEEDED,
                    sent.priority(),
                    sent.payload(),
                    cipher.seal(
                            new TaskMetadata(
                                    sent.id(),
                                    sent.tenant(),
                                    sent.agent(),
                                    sent.type(),
                                    sent.sessionId(),
                                    sent.generation()),
                            "{\"commandId\":\"c-remote\",\"exitCode\":0,"
                                    + "\"stdoutSha256\":{\"hex\":\"" + CommandResult.EMPTY_SHA256.toHex() + "\"},"
                                    + "\"stdoutBytes\":0,\"stderrSha256\":{\"hex\":\""
                                    + CommandResult.EMPTY_SHA256.toHex()
                                    + "\"},\"stderrBytes\":0,\"truncated\":false,\"timedOut\":false,\"outputIncomplete\":false}"),
                    null,
                    NOW,
                    NOW,
                    null,
                    NOW);

            gateway.finish(terminal);

            assertEquals(result, answer.get(5, TimeUnit.SECONDS));
            verify(tasks).acknowledge(sent.id());
            verify(local, never()).dispatch(any(), any());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void aLocalRouteUsesTheSocketFastPath() {
        WebSocketCommandGateway local = mock(WebSocketCommandGateway.class);
        AgentSessionRegistry registry = mock(AgentSessionRegistry.class);
        AgentSessionTaskStore tasks = mock(AgentSessionTaskStore.class);
        ClusteredCommandGateway gateway = new ClusteredCommandGateway(
                local,
                mock(AgentSessionHandler.class),
                registry,
                tasks,
                plaintextCipher(),
                Clock.fixed(NOW, Clock.systemUTC().getZone()),
                "owner-a",
                8);
        AgentRecord agent = agent();
        CommandExecutionSpec command = spec("c-local", "true");
        CommandResult result = new CommandResult(
                command.commandId(),
                0,
                CommandResult.EMPTY_SHA256,
                0,
                CommandResult.EMPTY_SHA256,
                0,
                false,
                false,
                false);
        when(registry.findActive(agent.tenant(), agent.id(), NOW))
                .thenReturn(java.util.Optional.of(route(agent, "owner-a")));
        when(local.dispatch(agent, command)).thenReturn(result);

        assertSame(result, gateway.dispatch(agent, command));
        verify(tasks, never()).enqueue(any());
    }

    @Test
    void aRemoteTimeoutKeepsItsType() throws Exception {
        WebSocketCommandGateway local = mock(WebSocketCommandGateway.class);
        AgentSessionHandler sessions = mock(AgentSessionHandler.class);
        AgentSessionRegistry registry = mock(AgentSessionRegistry.class);
        AgentSessionTaskStore tasks = mock(AgentSessionTaskStore.class);
        ClusteredCommandGateway gateway = new ClusteredCommandGateway(
                local,
                sessions,
                registry,
                tasks,
                plaintextCipher(),
                Clock.fixed(NOW, Clock.systemUTC().getZone()),
                "owner-a",
                8);
        AgentRecord agent = agent();
        CommandExecutionSpec command = spec("c-timeout", "true");
        when(registry.findActive(agent.tenant(), agent.id(), NOW))
                .thenReturn(java.util.Optional.of(route(agent, "owner-b")));
        CountDownLatch enqueued = new CountDownLatch(1);
        when(tasks.enqueue(any())).thenAnswer(call -> {
            enqueued.countDown();
            return ((NewTask) call.getArgument(0)).id();
        });

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<CommandResult> answer = executor.submit(() -> gateway.dispatch(agent, command));
            assertTrue(enqueued.await(5, TimeUnit.SECONDS));
            ArgumentCaptor<NewTask> captured = ArgumentCaptor.forClass(NewTask.class);
            verify(tasks).enqueue(captured.capture());
            Task terminal = mock(Task.class);
            when(terminal.id()).thenReturn(captured.getValue().id());
            when(terminal.state()).thenReturn(State.FAILED);
            when(terminal.failure()).thenReturn(FailureKind.COMMAND_TIMED_OUT);

            gateway.finish(terminal);

            ExecutionException failure = assertThrows(ExecutionException.class, () -> answer.get(5, TimeUnit.SECONDS));
            assertInstanceOf(CommandTimedOutException.class, failure.getCause());
            verify(tasks).acknowledge(captured.getValue().id());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void aTerminalTaskWithoutALocalWaiterIsStillAcknowledged() {
        AgentSessionTaskStore tasks = mock(AgentSessionTaskStore.class);
        ClusteredCommandGateway gateway = new ClusteredCommandGateway(
                mock(WebSocketCommandGateway.class),
                mock(AgentSessionHandler.class),
                mock(AgentSessionRegistry.class),
                tasks,
                plaintextCipher(),
                Clock.fixed(NOW, Clock.systemUTC().getZone()),
                "owner-a",
                8);
        Task terminal = mock(Task.class);
        UUID id = UUID.randomUUID();
        when(terminal.id()).thenReturn(id);

        gateway.finish(terminal);

        verify(tasks).acknowledge(id);
    }

    /**
     * The other half of the refusal slice: a REFUSED task is rebuilt into the same exception the local path
     * throws, with the machine's own code and field, instead of surfacing as an unreachable agent or timeout.
     */
    @Test
    void aRemoteRefusalKeepsTheMachinesCodeAndField() throws Exception {
        AgentSessionTaskStore tasks = mock(AgentSessionTaskStore.class);
        AgentSessionRegistry registry = mock(AgentSessionRegistry.class);
        ClusteredCommandGateway gateway = new ClusteredCommandGateway(
                mock(WebSocketCommandGateway.class),
                mock(AgentSessionHandler.class),
                registry,
                tasks,
                plaintextCipher(),
                Clock.fixed(NOW, Clock.systemUTC().getZone()),
                "owner-a",
                8);
        AgentRecord agent = agent();
        CommandExecutionSpec command = spec("c-refused", "true");
        when(registry.findActive(agent.tenant(), agent.id(), NOW))
                .thenReturn(java.util.Optional.of(route(agent, "owner-b")));
        CountDownLatch enqueued = new CountDownLatch(1);
        when(tasks.enqueue(any())).thenAnswer(call -> {
            enqueued.countDown();
            return ((NewTask) call.getArgument(0)).id();
        });

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<CommandResult> answer = executor.submit(() -> gateway.dispatch(agent, command));
            assertTrue(enqueued.await(5, TimeUnit.SECONDS));
            ArgumentCaptor<NewTask> captured = ArgumentCaptor.forClass(NewTask.class);
            verify(tasks).enqueue(captured.capture());
            NewTask sent = captured.getValue();
            TaskMetadata metadata = new TaskMetadata(
                    sent.id(), sent.tenant(), sent.agent(), sent.type(), sent.sessionId(), sent.generation());
            Task terminal = new Task(
                    sent.id(),
                    sent.tenant(),
                    sent.agent(),
                    sent.type(),
                    sent.originInstanceId(),
                    sent.targetInstanceId(),
                    sent.sessionId(),
                    sent.generation(),
                    State.FAILED,
                    sent.priority(),
                    sent.payload(),
                    plaintextCipher()
                            .seal(
                                    metadata,
                                    "{\"code\":\"EXEC_ENV_INVALID\",\"field\":\"LD_PRELOAD\","
                                            + "\"reason\":\"a name the peer may not set\"}"),
                    FailureKind.REFUSED,
                    NOW,
                    NOW,
                    null,
                    NOW);

            gateway.finish(terminal);

            ExecutionException failure = assertThrows(ExecutionException.class, () -> answer.get(5, TimeUnit.SECONDS));
            CommandRefusedException refused = assertInstanceOf(CommandRefusedException.class, failure.getCause());
            assertEquals("EXEC_ENV_INVALID", refused.code());
            assertEquals("LD_PRELOAD", refused.field());
            verify(tasks).acknowledge(sent.id());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void aRemotePolicyUnsupportedIsNotRecordedAsUnreachable() throws Exception {
        AgentSessionTaskStore tasks = mock(AgentSessionTaskStore.class);
        AgentSessionRegistry registry = mock(AgentSessionRegistry.class);
        ClusteredCommandGateway gateway = new ClusteredCommandGateway(
                mock(WebSocketCommandGateway.class),
                mock(AgentSessionHandler.class),
                registry,
                tasks,
                plaintextCipher(),
                Clock.fixed(NOW, Clock.systemUTC().getZone()),
                "owner-a",
                8);
        AgentRecord agent = agent();
        CommandExecutionSpec command = spec("c-policy", "true");
        when(registry.findActive(agent.tenant(), agent.id(), NOW))
                .thenReturn(java.util.Optional.of(route(agent, "owner-b")));
        CountDownLatch enqueued = new CountDownLatch(1);
        when(tasks.enqueue(any())).thenAnswer(call -> {
            enqueued.countDown();
            return ((NewTask) call.getArgument(0)).id();
        });

        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<CommandResult> answer = executor.submit(() -> gateway.dispatch(agent, command));
            assertTrue(enqueued.await(5, TimeUnit.SECONDS));
            ArgumentCaptor<NewTask> captured = ArgumentCaptor.forClass(NewTask.class);
            verify(tasks).enqueue(captured.capture());
            NewTask sent = captured.getValue();
            Task terminal = new Task(
                    sent.id(),
                    sent.tenant(),
                    sent.agent(),
                    sent.type(),
                    sent.originInstanceId(),
                    sent.targetInstanceId(),
                    sent.sessionId(),
                    sent.generation(),
                    State.FAILED,
                    sent.priority(),
                    sent.payload(),
                    null,
                    FailureKind.POLICY_UNSUPPORTED,
                    NOW,
                    NOW,
                    null,
                    NOW);

            gateway.finish(terminal);

            ExecutionException failure = assertThrows(ExecutionException.class, () -> answer.get(5, TimeUnit.SECONDS));
            assertInstanceOf(AgentPolicyUnsupportedException.class, failure.getCause());
            verify(tasks).acknowledge(sent.id());
        } finally {
            executor.shutdownNow();
        }
    }

    /** A root-less command, the shape a saved script sends; the routing does not care about the directory. */
    private static CommandExecutionSpec spec(String id, String argv) {
        return new CommandExecutionSpec(id, List.of(argv), null, null, 5_000, Map.of(), List.of(), null);
    }

    private static AgentRecord agent() {
        return new AgentRecord(AgentId.random(), TenantId.STANDALONE, "remote", "key", "1.0.0", NOW, NOW, null);
    }

    private static Route route(AgentRecord agent, String owner) {
        return new Route(
                agent.tenant(), agent.id(), "session-1", owner, 1, 0, SessionState.ACTIVE, NOW.plusSeconds(60));
    }

    private static AgentSessionTaskCipher plaintextCipher() {
        return new AgentSessionTaskCipher() {
            @Override
            public SealedSecret seal(TaskMetadata metadata, String plaintext) {
                return new SealedSecret("v1:" + plaintext, 1);
            }

            @Override
            public String open(TaskMetadata metadata, SealedSecret sealed) {
                return sealed.ciphertext().substring(3);
            }
        };
    }
}
