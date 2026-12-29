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

import com.lightningpom.core.AgentId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.port.AgentPolicyUnsupportedException;
import com.lightningpom.core.port.AgentSessionRegistry;
import com.lightningpom.core.port.AgentSessionRegistry.Route;
import com.lightningpom.core.port.AgentSessionTaskCipher;
import com.lightningpom.core.port.AgentSessionTaskStore;
import com.lightningpom.core.port.AgentSessionTaskStore.FailureKind;
import com.lightningpom.core.port.AgentSessionTaskStore.NewTask;
import com.lightningpom.core.port.AgentSessionTaskStore.Task;
import com.lightningpom.core.port.AgentSessionTaskStore.TaskMetadata;
import com.lightningpom.core.port.AgentSessionTaskStore.Type;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.CommandGateway;
import com.lightningpom.core.port.CommandRefusedException;
import com.lightningpom.core.port.CommandResultLostException;
import com.lightningpom.core.port.CommandTimedOutException;
import com.lightningpom.protocol.CommandExecutionSpec;
import com.lightningpom.protocol.CommandResult;
import com.lightningpom.session.FrameCodec;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

/** Local fast path plus encrypted shared-queue routing for cluster command dispatch. */
public final class ClusteredCommandGateway implements CommandGateway {

    private static final long SLACK_MILLIS = 10_000;
    private static final int DISPATCH_PRIORITY = 100;

    private final WebSocketCommandGateway local;
    private final AgentSessionHandler sessions;
    private final AgentSessionRegistry registry;
    private final AgentSessionTaskStore tasks;
    private final AgentSessionTaskCipher cipher;
    private final FrameCodec codec = new FrameCodec();
    private final Clock clock;
    private final String instanceId;
    private final int maxPending;
    private final Map<UUID, Pending> pending = new ConcurrentHashMap<>();

    public ClusteredCommandGateway(
            WebSocketCommandGateway local,
            AgentSessionHandler sessions,
            AgentSessionRegistry registry,
            AgentSessionTaskStore tasks,
            AgentSessionTaskCipher cipher,
            Clock clock,
            String instanceId,
            int maxPending) {
        this.local = local;
        this.sessions = sessions;
        this.registry = registry;
        this.tasks = tasks;
        this.cipher = cipher;
        this.clock = clock;
        this.instanceId = instanceId;
        if (maxPending < 1) {
            throw new IllegalArgumentException("maxPending must be positive");
        }
        this.maxPending = maxPending;
    }

    @Override
    public CommandResult dispatch(AgentRecord agent, CommandExecutionSpec spec) {
        Instant now = clock.instant();
        Route route = registry.findActive(agent.tenant(), agent.id(), now)
                .orElseThrow(() -> new AgentUnreachableException("agent " + agent.name() + " has no live session"));
        if (instanceId.equals(route.ownerInstanceId())) {
            return local.dispatch(agent, spec);
        }

        UUID taskId = UUID.randomUUID();
        TaskMetadata metadata = new TaskMetadata(
                taskId, agent.tenant(), agent.id(), Type.DISPATCH, route.sessionId(), route.generation());
        String plaintext = encodeBody(agent, spec);
        CompletableFuture<CommandResult> answer = new CompletableFuture<>();
        registerPending(taskId, spec, agent, answer);
        enqueue(agent, metadata, route, plaintext, taskId, now);
        return awaitResult(agent, spec, taskId, answer);
    }

    private String encodeBody(AgentRecord agent, CommandExecutionSpec spec) {
        try {
            return codec.encodeBody(spec);
        } catch (JacksonException serializationFailed) {
            throw new AgentUnreachableException(
                    "cannot serialize command for remote agent " + agent.name(), serializationFailed);
        }
    }

    private void registerPending(
            UUID taskId, CommandExecutionSpec spec, AgentRecord agent, CompletableFuture<CommandResult> answer) {
        synchronized (pending) {
            if (pending.size() >= maxPending) {
                throw new AgentUnreachableException("too many remote agent commands are already waiting");
            }
            pending.put(taskId, new Pending(answer, spec.commandId(), agent.name()));
        }
    }

    private void enqueue(
            AgentRecord agent, TaskMetadata metadata, Route route, String plaintext, UUID taskId, Instant now) {
        try {
            tasks.enqueue(new NewTask(
                    taskId,
                    agent.tenant(),
                    agent.id(),
                    Type.DISPATCH,
                    instanceId,
                    route.ownerInstanceId(),
                    route.sessionId(),
                    route.generation(),
                    DISPATCH_PRIORITY,
                    cipher.seal(metadata, plaintext),
                    now,
                    now));
        } catch (RuntimeException enqueueFailed) {
            pending.remove(taskId);
            throw new AgentUnreachableException("cannot enqueue command for agent " + agent.name(), enqueueFailed);
        }
    }

    private CommandResult awaitResult(
            AgentRecord agent, CommandExecutionSpec spec, UUID taskId, CompletableFuture<CommandResult> answer) {
        try {
            return answer.get(spec.timeoutMillis() + SLACK_MILLIS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            cancelPending(taskId);
            throw new CommandTimedOutException("no result for " + spec.commandId() + " from agent " + agent.name());
        } catch (InterruptedException e) {
            cancelPending(taskId);
            Thread.currentThread().interrupt();
            throw new CommandTimedOutException("interrupted awaiting " + spec.commandId());
        } catch (ExecutionException e) {
            pending.remove(taskId);
            rethrowKnownCause(e);
            throw new AgentUnreachableException("agent " + agent.name() + " failed to run the command", e);
        }
    }

    private void cancelPending(UUID taskId) {
        pending.remove(taskId);
        tasks.cancelIfPending(taskId, clock.instant());
    }

    private static void rethrowKnownCause(ExecutionException failure) {
        Throwable cause = failure.getCause();
        if (cause instanceof CommandResultLostException lost) {
            throw lost;
        }
        if (cause instanceof CommandTimedOutException timedOut) {
            throw timedOut;
        }
        if (cause instanceof AgentUnreachableException unreachable) {
            throw unreachable;
        }
        // The machine's own answers keep their type across the origin hop too: a refusal must not be
        // relabelled as an unreachable agent, or the run row would lose the reason the operator can act on.
        if (cause instanceof CommandRefusedException refused) {
            throw refused;
        }
        if (cause instanceof AgentPolicyUnsupportedException unsupported) {
            throw unsupported;
        }
    }

    @Override
    public AbortOutcome abort(AgentRecord agent, String commandId, String reason, Instant at) {
        return local.abort(agent, commandId, reason, at);
    }

    @Override
    public AbortOutcome abort(
            AgentRecord agent,
            String commandId,
            String reason,
            Instant at,
            String runId,
            String stageRunId,
            int attempt,
            String ackToken,
            boolean ackRequired) {
        return local.abort(agent, commandId, reason, at, runId, stageRunId, attempt, ackToken, ackRequired);
    }

    @Override
    public void disconnect(AgentId agent, String reason) {
        sessions.disconnectLocal(agent, reason);
    }

    /** Called by the origin-side scanner exactly once for each terminal task. */
    public void finish(Task task) {
        Pending waiter = pending.remove(task.id());
        try {
            if (waiter == null) {
                return;
            }
            if (task.state() == AgentSessionTaskStore.State.SUCCEEDED && task.result() != null) {
                CommandResult result =
                        codec.decodeBody(cipher.open(task.metadata(), task.result()), CommandResult.class);
                waiter.answer.complete(result);
            } else {
                waiter.answer.completeExceptionally(failure(task, waiter));
            }
        } catch (JacksonException | IllegalStateException | IllegalArgumentException failed) {
            waiter.answer.completeExceptionally(
                    new AgentUnreachableException("cannot read remote result for agent " + task.agent(), failed));
        } finally {
            tasks.acknowledge(task.id());
        }
    }

    public int pendingCount() {
        return pending.size();
    }

    private RuntimeException failure(Task task, Pending waiter) {
        if (task.failure() == FailureKind.REFUSED) {
            return refusal(task, waiter);
        }
        if (task.failure() == FailureKind.POLICY_UNSUPPORTED) {
            // The local path throws this before anything is sent; the owner reached the same conclusion.
            return new AgentPolicyUnsupportedException(waiter.agentName());
        }
        if (task.failure() == FailureKind.COMMAND_TIMED_OUT) {
            return new CommandTimedOutException("remote command timed out for agent " + task.agent());
        }
        if (task.failure() == FailureKind.RESULT_LOST) {
            return new CommandResultLostException("remote owner lost the result for agent " + task.agent());
        }
        if (task.failure() == FailureKind.AGENT_UNREACHABLE) {
            return new AgentUnreachableException("remote owner could not reach agent " + task.agent());
        }
        return new AgentUnreachableException("remote agent task was cancelled or failed for " + task.agent());
    }

    /**
     * The machine's refusal, rebuilt from the sealed detail the owning instance wrote down. If the detail
     * cannot be read the answer is still a refusal - never a timeout - with the code saying the exact reason
     * was lost.
     */
    private RuntimeException refusal(Task task, Pending waiter) {
        if (task.result() != null) {
            try {
                JsonNode detail = codec.decodeBody(cipher.open(task.metadata(), task.result()), JsonNode.class);
                return new CommandRefusedException(
                        waiter.commandId(),
                        detail.path("code").asString("REMOTE_REFUSED"),
                        detail.path("field").asString(""),
                        detail.path("reason").asString("the machine refused the command"));
            } catch (JacksonException | IllegalStateException | IllegalArgumentException unreadable) {
                // Fall through to the generic refusal below.

                System.getLogger(ClusteredCommandGateway.class.getName())
                        .log(System.Logger.Level.WARNING, "best-effort operation failed", unreadable);
            }
        }
        return new CommandRefusedException(
                waiter.commandId(),
                "REMOTE_REFUSED",
                "",
                "the owning instance reported a machine refusal without its detail");
    }

    private record Pending(CompletableFuture<CommandResult> answer, String commandId, String agentName) {}
}
