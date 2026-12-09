package com.lightningpom.controlplane.application;

import com.lightningpom.controlplane.session.AgentSessionHandler;
import com.lightningpom.controlplane.session.ClusteredCommandGateway;
import com.lightningpom.controlplane.session.WebSocketCommandGateway;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.port.AgentSessionRegistry;
import com.lightningpom.core.port.AgentSessionRegistry.Route;
import com.lightningpom.core.port.AgentSessionTaskCipher;
import com.lightningpom.core.port.AgentSessionTaskStore;
import com.lightningpom.core.port.AgentSessionTaskStore.FailureKind;
import com.lightningpom.core.port.AgentSessionTaskStore.Task;
import com.lightningpom.core.port.AgentSessionTaskStore.Type;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.CommandResultLostException;
import com.lightningpom.core.port.CommandTimedOutException;
import com.lightningpom.protocol.CommandExecutionSpec;
import com.lightningpom.protocol.CommandResult;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** Bounded owner/origin scanner for encrypted cluster agent-session tasks. */
public final class AgentSessionTaskDispatcher implements AutoCloseable {

    private static final long SLACK_MILLIS = 10_000;
    private static final long MAINTENANCE_MILLIS = 5_000;
    private final AgentSessionTaskStore tasks;
    private final AgentSessionRegistry registry;
    private final AgentSessionTaskCipher cipher;
    private final AgentStore agents;
    private final AgentSessionHandler sessions;
    private final WebSocketCommandGateway local;
    private final ClusteredCommandGateway origin;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Clock clock;
    private final String instanceId;
    private final int claimLimit;
    private final long defaultLeaseMillis;
    private final long retentionMillis;
    private final Semaphore permits;
    private final ExecutorService workers;
    private final ScheduledExecutorService heartbeats;
    private Instant lastMaintenance;

    public AgentSessionTaskDispatcher(
            AgentSessionTaskStore tasks,
            AgentSessionRegistry registry,
            AgentSessionTaskCipher cipher,
            AgentStore agents,
            AgentSessionHandler sessions,
            WebSocketCommandGateway local,
            ClusteredCommandGateway origin,
            Clock clock,
            String instanceId,
            int claimLimit,
            int maxWorkers,
            long defaultLeaseMillis,
            long retentionMillis) {
        this.tasks = tasks;
        this.registry = registry;
        this.cipher = cipher;
        this.agents = agents;
        this.sessions = sessions;
        this.local = local;
        this.origin = origin;
        this.clock = clock;
        this.instanceId = instanceId;
        if (claimLimit < 1 || maxWorkers < 1 || defaultLeaseMillis < 1 || retentionMillis < 1) {
            throw new IllegalArgumentException("cluster task limits must be positive");
        }
        this.claimLimit = claimLimit;
        this.defaultLeaseMillis = defaultLeaseMillis;
        this.retentionMillis = retentionMillis;
        this.permits = new Semaphore(maxWorkers);
        this.workers = Executors.newVirtualThreadPerTaskExecutor();
        this.heartbeats = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "agent-task-lease-heartbeat");
            thread.setDaemon(true);
            return thread;
        });
    }

    @Scheduled(fixedDelayString = "${lightningpom.agent.cluster.task-scan-millis:100}")
    public void scan() {
        tick(clock.instant());
    }

    /** One testable pass: expire stale leases, finish origin waits, then claim bounded owner work. */
    public void tick(Instant now) {
        if (lastMaintenance == null || !now.isBefore(lastMaintenance.plusMillis(MAINTENANCE_MILLIS))) {
            tasks.expire(now);
            tasks.sweep(now.minusMillis(retentionMillis));
            lastMaintenance = now;
        }
        for (Task task : tasks.terminalForOrigin(instanceId, claimLimit)) {
            origin.finish(task);
        }
        for (Task task : tasks.dueForOwner(instanceId, now, claimLimit)) {
            if (!permits.tryAcquire()) {
                continue;
            }
            try {
                Prepared prepared = prepare(task);
                Instant leaseUntil = now.plusMillis(prepared.leaseMillis);
                if (!tasks.claim(task.id(), instanceId, now, leaseUntil)) {
                    permits.release();
                    continue;
                }
                workers.execute(() -> {
                    ScheduledFuture<?> heartbeat = heartbeats.scheduleAtFixedRate(
                            () -> tasks.renewLease(
                                    task.id(), instanceId, clock.instant().plusMillis(prepared.leaseMillis)),
                            1,
                            1,
                            TimeUnit.SECONDS);
                    try {
                        process(task, prepared);
                    } finally {
                        heartbeat.cancel(false);
                        permits.release();
                    }
                });
            } catch (DataAccessException | RejectedExecutionException _) {
                permits.release();
                tasks.fail(task.id(), instanceId, FailureKind.ERROR, clock.instant());
            }
        }
    }

    private Prepared prepare(Task task) {
        if (task.type() == Type.DISCONNECT) {
            try {
                return new Prepared(defaultLeaseMillis, null, cipher.open(task.metadata(), task.payload()), null);
            } catch (IllegalStateException | IllegalArgumentException failed) {
                return new Prepared(defaultLeaseMillis, null, null, failed);
            }
        }
        try {
            CommandExecutionSpec spec =
                    mapper.readValue(cipher.open(task.metadata(), task.payload()), CommandExecutionSpec.class);
            return new Prepared(spec.timeoutMillis() + SLACK_MILLIS + 5_000, spec, null, null);
        } catch (JacksonException | IllegalStateException | IllegalArgumentException failed) {
            return new Prepared(defaultLeaseMillis, null, null, failed);
        }
    }

    private void process(Task task, Prepared prepared) {
        if (prepared.failure() != null) {
            tasks.fail(task.id(), instanceId, FailureKind.ERROR, clock.instant());
            return;
        }
        if (task.type() == Type.DISCONNECT) {
            sessions.disconnectLocal(task.agent(), task.sessionId(), task.generation(), prepared.reason());
            tasks.succeed(task.id(), instanceId, cipher.seal(task.metadata(), "closed"), clock.instant());
            return;
        }

        Optional<Route> route = registry.findActive(task.tenant(), task.agent(), clock.instant());
        if (route.isEmpty()
                || !instanceId.equals(route.get().ownerInstanceId())
                || !task.sessionId().equals(route.get().sessionId())
                || task.generation() != route.get().generation()) {
            tasks.fail(task.id(), instanceId, FailureKind.AGENT_UNREACHABLE, clock.instant());
            return;
        }
        Optional<AgentRecord> agent = agents.findById(task.tenant(), task.agent());
        if (agent.isEmpty() || agent.get().isRevoked()) {
            tasks.fail(task.id(), instanceId, FailureKind.AGENT_UNREACHABLE, clock.instant());
            return;
        }

        try {
            CommandResult result = local.dispatch(agent.get(), prepared.spec());
            String plaintext = mapper.writeValueAsString(result);
            tasks.succeed(task.id(), instanceId, cipher.seal(task.metadata(), plaintext), clock.instant());
        } catch (CommandTimedOutException _) {
            tasks.fail(task.id(), instanceId, FailureKind.COMMAND_TIMED_OUT, clock.instant());
        } catch (CommandResultLostException _) {
            tasks.fail(task.id(), instanceId, FailureKind.RESULT_LOST, clock.instant());
        } catch (AgentUnreachableException _) {
            tasks.fail(task.id(), instanceId, FailureKind.AGENT_UNREACHABLE, clock.instant());
        } catch (JacksonException | DataAccessException | IllegalStateException | IllegalArgumentException _) {
            tasks.fail(task.id(), instanceId, FailureKind.ERROR, clock.instant());
        }
    }

    @Override
    public void close() {
        workers.shutdownNow();
        heartbeats.shutdownNow();
    }

    private record Prepared(long leaseMillis, CommandExecutionSpec spec, String reason, RuntimeException failure) {}
}
