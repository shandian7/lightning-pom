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
package com.lightningpom.agent.session;

import com.lightningpom.agent.exec.ExecRoots;
import com.lightningpom.agent.exec.ExecutionEnvironment;
import com.lightningpom.agent.exec.ExecutionPolicy;
import com.lightningpom.agent.file.ServiceLogStore;
import com.lightningpom.agent.file.ServiceStateStore;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.ServiceActionResult;
import com.lightningpom.protocol.ServiceActualState;
import com.lightningpom.protocol.ServiceDefinitionAck;
import com.lightningpom.protocol.ServiceDefinitionFrame;
import com.lightningpom.protocol.ServiceDefinitionPayload;
import com.lightningpom.protocol.ServiceDesiredState;
import com.lightningpom.protocol.ServiceDesiredStateFrame;
import com.lightningpom.protocol.ServiceHealth;
import com.lightningpom.protocol.ServiceLogAction;
import com.lightningpom.protocol.ServiceLogRequest;
import com.lightningpom.protocol.ServiceLogResult;
import com.lightningpom.protocol.ServiceRestartPolicy;
import com.lightningpom.protocol.ServiceRuntimeReport;
import com.lightningpom.protocol.ServiceSnapshotFrame;
import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * The agent's supervisor: cache one definition per service, launch it through {@link ServiceLaunchers} (the
 * JAR/FILE/SCRIPT launchers), and use {@link ProcessHandle#onExit()} for the event that the process ended.
 * A crash restarts per the definition's policy with the {@link ServiceSupervision} backoff ladder; a sliding crash
 * window that reaches its threshold stops the service in {@code FAILED} until a manual start/restart clears it.
 *
 * <p>The worker is in the session package because every answer travels through {@link AgentFrameSender}, the same
 * package-private door the command and build workers use. Definition versions are monotonic: an older frame is
 * acknowledged as stale and never replaces the cached definition. The cache is in-memory and survives a session
 * reconnect (the dispatcher reuses this worker); surviving an agent restart is the durable cache's job, not
 * an invented in-memory substitute.
 */
final class AgentServiceWorker {

    private final Map<String, Managed> services = new LinkedHashMap<>();
    private final Map<String, Long> tombstones = new LinkedHashMap<>();
    private final ExecutorService commands = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("agent-service-", 0).factory());
    private final ScheduledExecutorService restartTimer = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("agent-service-restart").daemon().factory());
    private final ScheduledExecutorService probeTimer = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("agent-service-probe").daemon().factory());
    private final AgentFrameSender sender;
    private final ServiceSupervision supervision;
    private final ServiceLogStore logs;
    private final ServiceStateStore state;
    private final ExecutionPolicy policy;
    private volatile boolean closing;

    AgentServiceWorker(AgentFrameSender sender) {
        this(sender, ServiceSupervision.DEFAULT, ServiceLogStore.disabled(), ServiceStateStore.disabled());
    }

    /**
     * The policy a worker that was not given one runs under: the environment is narrowed, and nothing is
     * refused. A worker built without one is a test's worker or a deployment that has not configured the
     * execution roots yet; the day it is given the real policy, the same environment rules apply.
     */
    private static ExecutionPolicy defaultPolicy() {
        return ExecutionPolicy.shadowing(
                ExecRoots.disabled(),
                ExecutionEnvironment.baseline(),
                Clock.systemUTC().instant().plus(Duration.ofDays(30)));
    }

    AgentServiceWorker(AgentFrameSender sender, ServiceSupervision supervision) {
        this(sender, supervision, ServiceLogStore.disabled(), ServiceStateStore.disabled());
    }

    AgentServiceWorker(AgentFrameSender sender, ServiceSupervision supervision, ServiceLogStore logs) {
        this(sender, supervision, logs, ServiceStateStore.disabled());
    }

    AgentServiceWorker(
            AgentFrameSender sender, ServiceSupervision supervision, ServiceLogStore logs, ServiceStateStore state) {
        this(sender, supervision, logs, state, defaultPolicy());
    }

    AgentServiceWorker(
            AgentFrameSender sender,
            ServiceSupervision supervision,
            ServiceLogStore logs,
            ServiceStateStore state,
            ExecutionPolicy policy) {
        this.sender = sender;
        this.supervision = supervision;
        this.logs = logs;
        this.state = state;
        this.policy = policy;
        restore();
        probeTimer.scheduleWithFixedDelay(this::probeDue, 1, 1, TimeUnit.SECONDS);
    }

    /**
     * Brings back the last accepted definitions before the first session exists. Only {@code autoStart}
     * services are launched; everything else waits for an operator, offline or not.
     */
    private void restore() {
        ServiceStateStore.State cached = state.load();
        synchronized (services) {
            tombstones.putAll(cached.tombstones());
            for (ServiceDefinitionPayload definition : cached.definitions()) {
                Long tombstoned = tombstones.get(definition.serviceId());
                if (tombstoned != null && definition.version() <= tombstoned) {
                    continue;
                }
                Managed managed = new Managed(definition);
                services.put(definition.serviceId(), managed);
                if (definition.autoStart()) {
                    managed.desired = ServiceDesiredState.RUNNING;
                    commands.submit(() -> start(managed, false));
                }
            }
        }
    }

    void definition(ServiceDefinitionFrame frame) {
        if (closing) {
            return;
        }
        synchronized (services) {
            Managed current = services.get(frame.serviceId());
            Long tombstoned = tombstones.get(frame.serviceId());
            if (!frame.delete() && tombstoned != null && frame.version() <= tombstoned) {
                sendAck(frame, false, "TOMBSTONED");
                return;
            }
            if (!frame.delete() && current != null && current.definition.version() > frame.version()) {
                sendAck(frame, false, "STALE_VERSION");
                return;
            }
            if (frame.delete()) {
                if (current != null) {
                    stop(current);
                    closeSink(current);
                    logs.deleteAll(frame.serviceId());
                    services.remove(frame.serviceId());
                }
                // The version the delete was issued with is the floor: an older frame that crosses this one
                // must not bring the service back after an offline restart.
                tombstones.merge(frame.serviceId(), frame.version(), Math::max);
                persist();
                sendAck(frame, true, null);
                return;
            }
            ServiceDefinitionPayload definition = frame.definition();
            if (current != null
                    && current.definition.version() == definition.version()
                    && !current.definition.equals(definition)) {
                sendAck(frame, false, "VERSION_REUSED");
                return;
            }
            if (current != null && current.definition.equals(definition)) {
                // An identical re-delivery (the control plane's reconcile on reconnect) is a no-op: disturbing
                // the running process every time the session re-authenticates would restart a healthy service.
                sendAck(frame, true, null);
                return;
            }
            if (current != null) {
                stop(current);
                closeSink(current);
            }
            Managed managed = new Managed(definition);
            services.put(frame.serviceId(), managed);
            tombstones.remove(frame.serviceId());
            persist();
            sendAck(frame, true, null);
            if (definition.autoStart()) {
                synchronized (managed) {
                    managed.desired = ServiceDesiredState.RUNNING;
                }
                commands.submit(() -> start(managed, false));
            }
        }
    }

    /**
     * The reconcile boundary: everything cached but not named here was deleted while this agent was
     * offline. Stop it, forget its logs and keep a tombstone that refuses any older frame.
     */
    void snapshot(ServiceSnapshotFrame frame) {
        if (closing) {
            return;
        }
        Set<String> owned = new HashSet<>(frame.serviceIds());
        List<Managed> removed = new ArrayList<>();
        synchronized (services) {
            for (Managed managed : new ArrayList<>(services.values())) {
                String serviceId = managed.definition.serviceId();
                if (owned.contains(serviceId)) {
                    continue;
                }
                stop(managed);
                closeSink(managed);
                logs.deleteAll(serviceId);
                services.remove(serviceId);
                // No frame will ever carry this delete's version; any future upsert for the id must win by
                // existing at all, and the control plane never reuses a service id.
                tombstones.put(serviceId, Long.MAX_VALUE);
                removed.add(managed);
            }
            if (!removed.isEmpty()) {
                persist();
            }
        }
    }

    void desired(ServiceDesiredStateFrame frame) {
        if (closing) {
            return;
        }
        Managed managed;
        synchronized (services) {
            managed = services.get(frame.serviceId());
            if (managed == null) {
                sendResult(frame, false, null, "NO_DEFINITION");
                return;
            }
        }
        switch (frame.action()) {
            case START -> {
                synchronized (managed) {
                    managed.desired = ServiceDesiredState.RUNNING;
                    clearCrashes(managed);
                }
                boolean launched = start(managed, false);
                sendResult(frame, launched, managed.pid(), launched ? null : managed.lastError);
            }
            case STOP -> {
                stop(managed);
                sendResult(frame, true, null, null);
            }
            case RESTART -> {
                stop(managed);
                synchronized (managed) {
                    managed.desired = ServiceDesiredState.RUNNING;
                    clearCrashes(managed);
                }
                boolean launched = start(managed, false);
                sendResult(frame, launched, managed.pid(), launched ? null : managed.lastError);
            }
        }
    }

    void close() {
        closing = true;
        synchronized (services) {
            services.values().forEach(managed -> {
                stop(managed);
                closeSink(managed);
            });
        }
        restartTimer.shutdownNow();
        probeTimer.shutdownNow();
        commands.shutdownNow();
    }

    /**
     * One log request: a tail reads the newest lines, a clear removes the files. A clear closes the open
     * sink first - Windows refuses to delete a file a process holds - and reopens it so a running service keeps
     * logging. A refusal (an unreadable directory, a bad id) crosses the wire as an accepted=false result rather
     * than as a dropped frame, because the operator asked and deserves an answer.
     */
    void logRequest(ServiceLogRequest frame) {
        if (closing) {
            return;
        }
        try {
            if (frame.action() == ServiceLogAction.CLEAR) {
                int cleared = 0;
                Managed managed;
                synchronized (services) {
                    managed = services.get(frame.serviceId());
                }
                if (managed == null) {
                    cleared = logs.clear(frame.serviceId());
                } else {
                    synchronized (managed) {
                        boolean wasOpen = managed.sink != null;
                        closeSink(managed);
                        cleared = logs.clear(frame.serviceId());
                        if (wasOpen) {
                            managed.sink = logs.open(
                                    managed.definition.serviceId(),
                                    managed.definition.logMaxBytes(),
                                    managed.definition.logKeepFiles());
                        }
                    }
                }
                sendLogResult(new ServiceLogResult(
                        frame.requestId(), frame.serviceId(), frame.action(), true, null, false, 0, cleared, null));
            } else {
                ServiceLogStore.Tail tail = logs.tail(frame.serviceId(), frame.tailLines());
                sendLogResult(new ServiceLogResult(
                        frame.requestId(),
                        frame.serviceId(),
                        frame.action(),
                        true,
                        tail.text(),
                        tail.truncated(),
                        tail.lines(),
                        0,
                        null));
            }
        } catch (RuntimeException refused) {
            sendLogResult(new ServiceLogResult(
                    frame.requestId(), frame.serviceId(), frame.action(), false, null, false, 0, 0, reason(refused)));
        }
    }

    /** One scan a second; each service is asked no more often than its own interval. */
    private void probeDue() {
        if (closing) {
            return;
        }
        long now = System.currentTimeMillis();
        List<Managed> due = new ArrayList<>();
        synchronized (services) {
            for (Managed managed : services.values()) {
                if (managed.actual != ServiceActualState.RUNNING
                        || !managed.definition.probe().enabled()) {
                    continue;
                }
                if (now >= managed.nextProbeAt) {
                    managed.nextProbeAt = now + managed.definition.probe().intervalSeconds() * 1_000L;
                    due.add(managed);
                }
            }
        }
        for (Managed managed : due) {
            commands.submit(() -> probe(managed));
        }
    }

    /**
     * Applies one verdict. Only a state change is reported; a probe that fails while the service is already
     * UNHEALTHY updates the reason in memory and waits for the next report, so a down service does not turn
     * into a frame per interval.
     */
    private void probe(Managed managed) {
        ServiceProbeRunner.Outcome outcome;
        try {
            outcome = ServiceProbeRunner.probe(managed.definition.probe());
        } catch (RuntimeException failure) {
            outcome = new ServiceProbeRunner.Outcome(false, failure.getClass().getSimpleName());
        }
        boolean tripped = false;
        synchronized (managed) {
            if (closing || managed.actual != ServiceActualState.RUNNING) {
                return;
            }
            if (outcome.healthy()) {
                boolean changed = managed.health != ServiceHealth.HEALTHY || managed.probeError != null;
                managed.health = ServiceHealth.HEALTHY;
                managed.probeFailures = 0;
                managed.probeError = null;
                if (changed) {
                    report(managed);
                }
                return;
            }
            managed.probeFailures++;
            managed.probeError = outcome.detail();
            if (managed.probeFailures >= managed.definition.probe().failureThreshold()
                    && managed.health != ServiceHealth.UNHEALTHY) {
                managed.health = ServiceHealth.UNHEALTHY;
                report(managed);
                // Only the transition trips the restart: a probe that keeps failing on an already-UNHEALTHY
                // service must not restart it every interval.
                tripped = true;
            }
        }
        if (tripped) {
            // Outside the monitor: stopping waits on the child, and the onExit callback needs the same lock.
            autoRestart(managed);
        }
    }

    /**
     * Probe-failure restart (P2#16). This is the one place the monitor acts instead of reporting: a service
     * whose probe crossed its failure threshold is restarted under the definition's own policy, and the same
     * crash window caps how often. NEVER means the operator asked the platform to observe only, and a service
     * that already burned its crash budget goes FAILED for a human - the supervisor does not fight a crash loop.
     */
    private void autoRestart(Managed managed) {
        synchronized (managed) {
            if (closing
                    || managed.actual != ServiceActualState.RUNNING
                    || managed.desired == ServiceDesiredState.STOPPED) {
                return;
            }
            if (managed.definition.restartPolicy() == ServiceRestartPolicy.NEVER) {
                return;
            }
            addCrash(managed);
            if (managed.crashes.size() >= supervision.crashThreshold()) {
                managed.actual = ServiceActualState.FAILED;
                managed.lastError = "unhealthy " + managed.crashes.size() + " times inside the crash window";
                report(managed);
                return;
            }
        }
        stop(managed);
        synchronized (managed) {
            if (closing) {
                return;
            }
            managed.desired = ServiceDesiredState.RUNNING;
            managed.actual = ServiceActualState.STARTING;
        }
        start(managed, true);
    }

    /** One atomic write of the definitions and tombstones; called under the services monitor. */
    private void persist() {
        if (!state.enabled()) {
            return;
        }
        List<ServiceDefinitionPayload> definitions = new ArrayList<>(services.size());
        for (Managed managed : services.values()) {
            definitions.add(managed.definition);
        }
        state.save(new ServiceStateStore.State(definitions, new LinkedHashMap<>(tombstones)));
    }

    private boolean start(Managed managed, boolean supervisorRestart) {
        synchronized (managed) {
            if (managed.desired != ServiceDesiredState.RUNNING) {
                return false;
            }
            if (managed.process != null && managed.process.isAlive()) {
                return true;
            }
            try {
                managed.process = ServiceLaunchers.start(managed.definition, policy);
                if (managed.sink == null) {
                    managed.sink = logs.open(
                            managed.definition.serviceId(),
                            managed.definition.logMaxBytes(),
                            managed.definition.logKeepFiles());
                }
                pump(managed.process.getInputStream(), managed);
                pump(managed.process.getErrorStream(), managed);
                if (supervisorRestart) {
                    managed.restartCount++;
                }
                managed.actual = ServiceActualState.RUNNING;
                managed.exitCode = null;
                managed.lastError = null;
                managed.health = ServiceHealth.UNKNOWN;
                managed.probeFailures = 0;
                managed.probeError = null;
                managed.nextProbeAt =
                        System.currentTimeMillis() + managed.definition.probe().intervalSeconds() * 1_000L;
                Managed watched = managed;
                managed.process.onExit().thenAccept(process -> ended(watched, process.exitValue()));
                report(managed);
                return true;
            } catch (IOException | RuntimeException failure) {
                managed.process = null;
                crash(managed, null, reason(failure));
                return false;
            }
        }
    }

    private void stop(Managed managed) {
        Process process;
        synchronized (managed) {
            managed.desired = ServiceDesiredState.STOPPED;
            cancelPendingRestart(managed);
            if (managed.process == null || !managed.process.isAlive()) {
                managed.actual = ServiceActualState.STOPPED;
                resetHealth(managed);
                report(managed);
                return;
            }
            managed.actual = ServiceActualState.STOPPING;
            process = managed.process;
        }
        // Never wait for a child while holding the monitor: MonitorBlockingInventoryTest refuses a blocking
        // wait that could pin a virtual-thread carrier, and the onExit callback needs the same lock to publish.
        process.destroy();
        try {
            process.waitFor();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        synchronized (managed) {
            if (managed.process == process) {
                managed.process = null;
                managed.actual = ServiceActualState.STOPPED;
                resetHealth(managed);
                report(managed);
            }
        }
    }

    private void ended(Managed managed, int exitCode) {
        synchronized (managed) {
            if (managed.process == null) {
                return;
            }
            managed.process = null;
            managed.exitCode = exitCode;
            resetHealth(managed);
            if (managed.desired == ServiceDesiredState.STOPPED) {
                // An intentional stop (or a definition replace) is not a crash, whatever exit code destroy gave.
                managed.actual = ServiceActualState.STOPPED;
                report(managed);
                return;
            }
            boolean failure = exitCode != 0;
            if (failure) {
                managed.lastError = "process exited " + exitCode;
                addCrash(managed);
            }
            boolean restart = switch (managed.definition.restartPolicy()) {
                case NEVER -> false;
                case ON_FAILURE -> failure;
                case ALWAYS -> true;
            };
            boolean gaveUp = failure && managed.crashes.size() >= supervision.crashThreshold();
            if (!restart || gaveUp) {
                managed.actual = failure ? ServiceActualState.FAILED : ServiceActualState.STOPPED;
                report(managed);
                return;
            }
            managed.actual = ServiceActualState.STARTING;
            long delay = failure
                    ? supervision.delayFor(managed.backoffIndex)
                    : supervision.backoffMillis()[0];
            if (failure) {
                managed.backoffIndex++;
            }
            report(managed);
            scheduleRestart(managed, delay);
        }
    }

    /** A launch that never produced a process is a crash too: it counts in the window and backs off like one. */
    private void crash(Managed managed, Integer exitCode, String error) {
        resetHealth(managed);
        managed.exitCode = exitCode;
        managed.lastError = error;
        addCrash(managed);
        boolean restart = managed.definition.restartPolicy() != ServiceRestartPolicy.NEVER;
        if (!restart || managed.crashes.size() >= supervision.crashThreshold()) {
            managed.actual = ServiceActualState.FAILED;
            report(managed);
            return;
        }
        managed.actual = ServiceActualState.STARTING;
        long delay = supervision.delayFor(managed.backoffIndex);
        managed.backoffIndex++;
        report(managed);
        scheduleRestart(managed, delay);
    }

    private void restartIfWanted(Managed managed) {
        synchronized (managed) {
            managed.pendingRestart = null;
            if (closing
                    || managed.desired != ServiceDesiredState.RUNNING
                    || managed.actual == ServiceActualState.FAILED
                    || (managed.process != null && managed.process.isAlive())) {
                return;
            }
        }
        start(managed, true);
    }

    private void scheduleRestart(Managed managed, long delayMillis) {
        managed.pendingRestart = restartTimer.schedule(
                () -> commands.submit(() -> restartIfWanted(managed)), delayMillis, TimeUnit.MILLISECONDS);
    }

    private void cancelPendingRestart(Managed managed) {
        ScheduledFuture<?> pending = managed.pendingRestart;
        if (pending != null) {
            pending.cancel(false);
            managed.pendingRestart = null;
        }
    }

    private void addCrash(Managed managed) {
        long now = System.currentTimeMillis();
        managed.crashes.addLast(now);
        while (!managed.crashes.isEmpty() && now - managed.crashes.peekFirst() > supervision.crashWindowMillis()) {
            managed.crashes.removeFirst();
        }
        while (managed.crashes.size() > ServiceRuntimeReport.MAX_CRASH_TIMESTAMPS) {
            managed.crashes.removeFirst();
        }
    }

    private void clearCrashes(Managed managed) {
        managed.crashes.clear();
        managed.backoffIndex = 0;
    }

    /** A service that is not running has no health claim; the next probe starts from UNKNOWN again. */
    private static void resetHealth(Managed managed) {
        managed.health = ServiceHealth.UNKNOWN;
        managed.probeFailures = 0;
        managed.probeError = null;
    }

    private void report(Managed managed) {
        ServiceDefinitionPayload definition = managed.definition;
        try {
            sender.send(
                    MsgType.SERVICE_RUNTIME,
                    new ServiceRuntimeReport(
                            definition.serviceId(),
                            definition.agentId(),
                            managed.desired,
                            managed.actual,
                            managed.pid(),
                            managed.exitCode,
                            managed.restartCount,
                            new ArrayList<>(managed.crashes),
                            managed.lastError,
                            Instant.now().toEpochMilli(),
                            definition.version(),
                            managed.health,
                            managed.probeError));
        } catch (RuntimeException bestEffortFailure) {
            // swallow: a report that cannot be sent is not a reason to stop the process; the next report carries the
            // state.

            System.getLogger(AgentServiceWorker.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    private void sendAck(ServiceDefinitionFrame frame, boolean accepted, String reason) {
        try {
            sender.send(
                    MsgType.SERVICE_DEFINITION_ACK,
                    new ServiceDefinitionAck(frame.requestId(), frame.serviceId(), frame.version(), accepted, reason));
        } catch (RuntimeException bestEffortFailure) {
            // swallow: session gone - there is nothing left to report to.

            System.getLogger(AgentServiceWorker.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    private void sendResult(ServiceDesiredStateFrame frame, boolean accepted, Long pid, String reason) {
        try {
            sender.send(
                    MsgType.SERVICE_ACTION_RESULT,
                    new ServiceActionResult(frame.requestId(), frame.serviceId(), accepted, pid, reason));
        } catch (RuntimeException bestEffortFailure) {
            // swallow: session gone - there is nothing left to report to.

            System.getLogger(AgentServiceWorker.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    private void sendLogResult(ServiceLogResult result) {
        try {
            sender.send(MsgType.SERVICE_LOG_RESULT, result);
        } catch (RuntimeException bestEffortFailure) {
            // swallow: session gone - there is nothing left to report to.

            System.getLogger(AgentServiceWorker.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    /**
     * Both streams feed the managed service's current sink, whose writes are serialized; EOF ends one pump, not
     * the service. The sink is read per chunk rather than captured, because a clear swaps it under a running
     * process and the output after the clear belongs in the new file.
     */
    private void pump(InputStream stream, Managed managed) {
        commands.submit(() -> {
            byte[] buffer = new byte[8 * 1024];
            try (stream) {
                int read;
                while ((read = stream.read(buffer)) >= 0) {
                    ServiceLogStore.Sink sink = managed.sink;
                    if (sink != null) {
                        sink.write(buffer, 0, read);
                    }
                }
            } catch (IOException | RuntimeException bestEffortFailure) {
                // A stream that fails or a sink that is closed at shutdown is not a reason to stop the service.

                System.getLogger(AgentServiceWorker.class.getName())
                        .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
            }
        });
    }

    private void closeSink(Managed managed) {
        if (managed.sink != null) {
            try {
                managed.sink.close();
            } catch (RuntimeException bestEffortFailure) {
                // swallow: a sink that cannot close loses its tail, not the service.

                System.getLogger(AgentServiceWorker.class.getName())
                        .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
            }
            managed.sink = null;
        }
    }

    private static String reason(Throwable failure) {
        String message = failure.getMessage();
        if (message == null || message.isBlank()) {
            message = failure.getClass().getSimpleName();
        }
        return message.length() <= 512 ? message : message.substring(0, 512);
    }

    private static final class Managed {
        private final ServiceDefinitionPayload definition;
        private Process process;
        private volatile ServiceLogStore.Sink sink;
        private ServiceActualState actual = ServiceActualState.STOPPED;
        private ServiceDesiredState desired = ServiceDesiredState.STOPPED;
        private Integer exitCode;
        private String lastError;
        private ServiceHealth health = ServiceHealth.UNKNOWN;
        private int probeFailures;
        private String probeError;
        private long nextProbeAt;
        private int restartCount;
        private int backoffIndex;
        private final Deque<Long> crashes = new ArrayDeque<>();
        private ScheduledFuture<?> pendingRestart;

        private Managed(ServiceDefinitionPayload definition) {
            this.definition = definition;
        }

        private Long pid() {
            return process == null ? null : process.pid();
        }
    }
}
