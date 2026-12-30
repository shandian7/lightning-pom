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

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.concurrency.BoundedContextExecutor;
import com.lightningpom.core.port.AgentPolicyUnsupportedException;
import com.lightningpom.core.port.AgentSessionRegistry;
import com.lightningpom.core.port.AgentSessionRegistry.Route;
import com.lightningpom.core.port.AgentSessionTaskCipher;
import com.lightningpom.core.port.AgentSessionTaskStore;
import com.lightningpom.core.port.AgentSessionTaskStore.FailureKind;
import com.lightningpom.core.port.AgentSessionTaskStore.Task;
import com.lightningpom.core.port.AgentSessionTaskStore.Type;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.CommandRefusedException;
import com.lightningpom.core.port.CommandResultLostException;
import com.lightningpom.core.port.CommandTimedOutException;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.gateway.controlplane.session.AgentSessionHandler;
import com.lightningpom.gateway.controlplane.session.ClusteredCommandGateway;
import com.lightningpom.gateway.controlplane.session.WebSocketCommandGateway;
import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import com.lightningpom.protocol.CommandExecutionSpec;
import com.lightningpom.protocol.CommandResult;
import com.lightningpom.session.FrameCodec;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executor;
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

/** Bounded owner/origin scanner for encrypted cluster agent-session tasks. */
public final class AgentSessionTaskDispatcher implements AutoCloseable {

    private static final long SLACK_MILLIS = 10_000;
    private static final long MAINTENANCE_MILLIS = 5_000;
    private static final System.Logger LOG = System.getLogger(AgentSessionTaskDispatcher.class.getName());
    private final AgentSessionTaskStore tasks;
    private final AgentSessionRegistry registry;
    private final AgentSessionTaskCipher cipher;
    private final AgentStore agents;
    private final AgentSessionHandler sessions;
    private final WebSocketCommandGateway local;
    private final ClusteredCommandGateway origin;
    private final FrameCodec codec = new FrameCodec();
    private final Clock clock;
    private final String instanceId;
    private final int claimLimit;
    private final long defaultLeaseMillis;
    private final long retentionMillis;
    private final Semaphore permits;
    /**
     * The worker pool's lifecycle is this class's (claim budget plus interrupt-on-close); the dispatch view only
     * adds the scanner thread's context - MDC and permission state - to each task.
     */
    private final Executor contextWorkers;

    private final ExecutorService workers;
    private final ScheduledExecutorService heartbeats;
    private final ControlPlaneMetrics metrics;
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
        this(
                tasks,
                registry,
                cipher,
                agents,
                sessions,
                local,
                origin,
                clock,
                instanceId,
                claimLimit,
                maxWorkers,
                defaultLeaseMillis,
                retentionMillis,
                ControlPlaneMetrics.unrecorded());
    }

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
            long retentionMillis,
            ControlPlaneMetrics metrics) {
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
        this.contextWorkers = BoundedContextExecutor.contextOnly(this.workers);
        this.heartbeats = Executors.newSingleThreadScheduledExecutor(runnable ->
                Thread.ofPlatform().daemon().name("agent-task-lease-heartbeat").unstarted(runnable));
        this.metrics = metrics;
    }

    @Scheduled(fixedDelayString = "${lightningpom.agent.cluster.task-scan-millis:100}")
    public void scan() {
        PermissionContext.legacyEntry("scheduler.agentSessionTaskDispatcher.scan", this::scanBody);
    }

    private void scanBody() {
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
                contextWorkers.execute(() -> {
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
            } catch (DataAccessException | RejectedExecutionException failure) {
                permits.release();
                metrics.schedulerFailed(failure.getClass().getSimpleName());
                fail(task, FailureKind.ERROR, null, failure);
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
                    codec.decodeBody(cipher.open(task.metadata(), task.payload()), CommandExecutionSpec.class);
            return new Prepared(spec.timeoutMillis() + SLACK_MILLIS + 5_000, spec, null, null);
        } catch (JacksonException | IllegalStateException | IllegalArgumentException failed) {
            return new Prepared(defaultLeaseMillis, null, null, failed);
        }
    }

    private void process(Task task, Prepared prepared) {
        if (prepared.failure() != null) {
            fail(task, FailureKind.ERROR, null, prepared.failure());
            return;
        }
        if (task.type() == Type.DISCONNECT) {
            sessions.disconnectLocal(task.agent(), task.sessionId(), task.generation(), prepared.reason());
            tasks.succeed(task.id(), instanceId, cipher.seal(task.metadata(), "closed"), clock.instant());
            return;
        }

        Optional<Route> route = registry.findActive(task.tenant(), task.agent(), clock.instant());
        if (routeLost(task, route)) {
            LOG.log(
                    System.Logger.Level.WARNING,
                    "cluster agent-session task " + task.id() + " type=" + task.type() + " agent=" + task.agent()
                            + " is no longer routed to this session");
            tasks.fail(task.id(), instanceId, FailureKind.AGENT_UNREACHABLE, clock.instant());
            return;
        }
        Optional<AgentRecord> agent = agents.findById(task.tenant(), task.agent());
        if (agent.isEmpty() || agent.get().isRevoked()) {
            LOG.log(
                    System.Logger.Level.WARNING,
                    "cluster agent-session task " + task.id() + " type=" + task.type() + " agent=" + task.agent()
                            + " is missing or revoked");
            tasks.fail(task.id(), instanceId, FailureKind.AGENT_UNREACHABLE, clock.instant());
            return;
        }

        dispatchOrRecordFailure(task, agent.get(), prepared.spec());
    }

    /** The route must still name this owner, this session and this generation; anything else is unreachable. */
    private boolean routeLost(Task task, Optional<Route> route) {
        return route.isEmpty()
                || !instanceId.equals(route.get().ownerInstanceId())
                || !task.sessionId().equals(route.get().sessionId())
                || task.generation() != route.get().generation();
    }

    /** One local dispatch; every failure kind keeps its own mapping so the origin rebuilds the cause. */
    private void dispatchOrRecordFailure(Task task, AgentRecord agent, CommandExecutionSpec spec) {
        try {
            CommandResult result = local.dispatch(agent, spec);
            String plaintext = codec.encodeBody(result);
            tasks.succeed(task.id(), instanceId, cipher.seal(task.metadata(), plaintext), clock.instant());
        } catch (CommandTimedOutException timedOut) {
            fail(task, FailureKind.COMMAND_TIMED_OUT, null, timedOut);
        } catch (CommandResultLostException lost) {
            fail(task, FailureKind.RESULT_LOST, null, lost);
        } catch (AgentUnreachableException unreachable) {
            fail(task, FailureKind.AGENT_UNREACHABLE, null, unreachable);
        } catch (CommandRefusedException refused) {
            // The machine answered: its refusal keeps its own kind and its code/field/reason ride sealed in
            // the task, so the origin rebuilds CommandRefusedException instead of recording a timeout. Without
            // this catch the task stayed LEASED until the lease expired, which is longer than the origin waits.
            fail(task, FailureKind.REFUSED, sealRefusal(task, refused), refused);
        } catch (AgentPolicyUnsupportedException unsupported) {
            fail(task, FailureKind.POLICY_UNSUPPORTED, null, unsupported);
        } catch (JacksonException | DataAccessException | IllegalStateException | IllegalArgumentException failed) {
            fail(task, FailureKind.ERROR, null, failed);
        }
    }

    private void fail(Task task, FailureKind kind, SealedSecret detail, Throwable failure) {
        LOG.log(
                System.Logger.Level.WARNING,
                "cluster agent-session task " + task.id() + " type=" + task.type() + " agent=" + task.agent()
                        + " failed kind=" + kind,
                failure);
        if (detail == null) {
            tasks.fail(task.id(), instanceId, kind, clock.instant());
        } else {
            tasks.fail(task.id(), instanceId, kind, detail, clock.instant());
        }
    }

    private SealedSecret sealRefusal(Task task, CommandRefusedException refused) {
        try {
            return cipher.seal(
                    task.metadata(),
                    codec.encodeBody(Map.of(
                            "code", refused.code(),
                            "field", refused.field(),
                            "reason", refused.getMessage())));
        } catch (JacksonException | IllegalStateException | IllegalArgumentException unsealed) {
            // The kind alone still tells the origin this was a refusal rather than a timeout; the exact
            // code is the only loss, and a second failure here must not overwrite the first.
            LOG.log(
                    System.Logger.Level.WARNING,
                    "cluster agent-session task " + task.id() + " refusal detail could not be sealed",
                    unsealed);
            return null;
        }
    }

    @Override
    public void close() {
        workers.shutdownNow();
        heartbeats.shutdownNow();
    }

    private record Prepared(long leaseMillis, CommandExecutionSpec spec, String reason, RuntimeException failure) {}
}
