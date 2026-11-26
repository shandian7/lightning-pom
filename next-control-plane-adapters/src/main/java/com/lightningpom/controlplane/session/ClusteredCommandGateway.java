package com.lightningpom.controlplane.session;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.agent.AgentRecord;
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
import com.lightningpom.core.port.CommandResultLostException;
import com.lightningpom.core.port.CommandTimedOutException;
import com.lightningpom.protocol.CommandDispatch;
import com.lightningpom.protocol.CommandResult;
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
import tools.jackson.databind.ObjectMapper;

/** Local fast path plus encrypted shared-queue routing for cluster command dispatch. */
public final class ClusteredCommandGateway implements CommandGateway {

    private static final long SLACK_MILLIS = 10_000;
    private static final int DISPATCH_PRIORITY = 100;

    private final WebSocketCommandGateway local;
    private final AgentSessionHandler sessions;
    private final AgentSessionRegistry registry;
    private final AgentSessionTaskStore tasks;
    private final AgentSessionTaskCipher cipher;
    private final ObjectMapper mapper = new ObjectMapper();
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
    public CommandResult dispatch(AgentRecord agent, CommandDispatch command) {
        Instant now = clock.instant();
        Route route = registry.findActive(agent.tenant(), agent.id(), now)
                .orElseThrow(() -> new AgentUnreachableException("agent " + agent.name() + " has no live session"));
        if (instanceId.equals(route.ownerInstanceId())) {
            return local.dispatch(agent, command);
        }

        UUID taskId = UUID.randomUUID();
        TaskMetadata metadata = new TaskMetadata(
                taskId, agent.tenant(), agent.id(), Type.DISPATCH, route.sessionId(), route.generation());
        String plaintext;
        try {
            plaintext = mapper.writeValueAsString(command);
        } catch (JacksonException serializationFailed) {
            throw new AgentUnreachableException(
                    "cannot serialize command for remote agent " + agent.name(), serializationFailed);
        }
        CompletableFuture<CommandResult> answer = new CompletableFuture<>();
        synchronized (pending) {
            if (pending.size() >= maxPending) {
                throw new AgentUnreachableException("too many remote agent commands are already waiting");
            }
            pending.put(taskId, new Pending(answer));
        }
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

        try {
            return answer.get(command.timeoutMillis() + SLACK_MILLIS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            pending.remove(taskId);
            tasks.cancelIfPending(taskId, clock.instant());
            throw new CommandTimedOutException("no result for " + command.commandId() + " from agent " + agent.name());
        } catch (InterruptedException e) {
            pending.remove(taskId);
            tasks.cancelIfPending(taskId, clock.instant());
            Thread.currentThread().interrupt();
            throw new CommandTimedOutException("interrupted awaiting " + command.commandId());
        } catch (ExecutionException e) {
            pending.remove(taskId);
            if (e.getCause() instanceof CommandResultLostException lost) {
                throw lost;
            }
            if (e.getCause() instanceof CommandTimedOutException timedOut) {
                throw timedOut;
            }
            if (e.getCause() instanceof AgentUnreachableException unreachable) {
                throw unreachable;
            }
            throw new AgentUnreachableException("agent " + agent.name() + " failed to run the command", e);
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
                        mapper.readValue(cipher.open(task.metadata(), task.result()), CommandResult.class);
                waiter.answer.complete(result);
            } else {
                waiter.answer.completeExceptionally(failure(task));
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

    private static RuntimeException failure(Task task) {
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

    private record Pending(CompletableFuture<CommandResult> answer) {}
}
