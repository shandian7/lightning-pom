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
import com.lightningpom.protocol.ServiceDefinitionFrame;
import com.lightningpom.protocol.ServiceDefinitionPayload;
import com.lightningpom.protocol.ServiceDesiredState;
import com.lightningpom.protocol.ServiceDesiredStateFrame;
import com.lightningpom.protocol.ServiceLogRequest;
import com.lightningpom.protocol.ServiceSnapshotFrame;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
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

    private final Map<String, ManagedService> services = new LinkedHashMap<>();
    private final Map<String, Long> tombstones = new LinkedHashMap<>();
    private final ExecutorService commands = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("agent-service-", 0).factory());
    private final ScheduledExecutorService restartTimer = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("agent-service-restart").daemon().factory());
    private final ScheduledExecutorService probeTimer = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("agent-service-probe").daemon().factory());
    private final ServiceLogStore logs;
    private final ServiceStateStore state;
    private final ServiceReports reports;
    private final ServiceProcessSupervisor process;
    private final ServiceLogRequests logRequests;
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
        this.logs = logs;
        this.state = state;
        this.reports = new ServiceReports(sender);
        this.process = new ServiceProcessSupervisor(
                supervision, restartTimer, commands, services, logs, policy, reports, () -> closing);
        this.logRequests = new ServiceLogRequests(logs, reports, services, () -> closing);
        restore();
        probeTimer.scheduleWithFixedDelay(process::probeDue, 1, 1, TimeUnit.SECONDS);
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
                ManagedService managed = new ManagedService(definition);
                services.put(definition.serviceId(), managed);
                if (definition.autoStart()) {
                    managed.desired = ServiceDesiredState.RUNNING;
                    commands.execute(() -> process.start(managed, false));
                }
            }
        }
    }

    void definition(ServiceDefinitionFrame frame) {
        if (closing) {
            return;
        }
        synchronized (services) {
            ManagedService current = services.get(frame.serviceId());
            if (rejectStaleFrame(frame, current)) {
                return;
            }
            if (frame.delete()) {
                applyDelete(frame, current);
                return;
            }
            ServiceDefinitionPayload definition = frame.definition();
            if (rejectRedundantUpdate(frame, definition, current)) {
                return;
            }
            adoptDefinition(frame, definition, current);
        }
    }

    /** Tombstoned or older-than-cached frames are acknowledged as stale and never touch the service. */
    private boolean rejectStaleFrame(ServiceDefinitionFrame frame, ManagedService current) {
        Long tombstoned = tombstones.get(frame.serviceId());
        if (!frame.delete() && tombstoned != null && frame.version() <= tombstoned) {
            reports.ack(frame, false, "TOMBSTONED");
            return true;
        }
        if (!frame.delete() && current != null && current.definition.version() > frame.version()) {
            reports.ack(frame, false, "STALE_VERSION");
            return true;
        }
        return false;
    }

    /** A delete stops the running service, drops its logs, and leaves a version floor as its tombstone. */
    private void applyDelete(ServiceDefinitionFrame frame, ManagedService current) {
        if (current != null) {
            process.stop(current);
            ServiceLogRequests.closeSink(current);
            logs.deleteAll(frame.serviceId());
            services.remove(frame.serviceId());
        }
        // The version the delete was issued with is the floor: an older frame that crosses this one
        // must not bring the service back after an offline restart.
        tombstones.merge(frame.serviceId(), frame.version(), Math::max);
        persist();
        reports.ack(frame, true, null);
    }

    /**
     * A same-version payload that differs reuses the version; an identical re-delivery (the control plane's
     * reconcile on reconnect) is a no-op: disturbing the running process every time the session
     * re-authenticates would restart a healthy service.
     */
    private boolean rejectRedundantUpdate(
            ServiceDefinitionFrame frame, ServiceDefinitionPayload definition, ManagedService current) {
        if (current != null
                && current.definition.version() == definition.version()
                && !current.definition.equals(definition)) {
            reports.ack(frame, false, "VERSION_REUSED");
            return true;
        }
        if (current != null && current.definition.equals(definition)) {
            reports.ack(frame, true, null);
            return true;
        }
        return false;
    }

    /** Stops the old instance, caches the new definition, clears its tombstone, persists and maybe auto-starts. */
    private void adoptDefinition(
            ServiceDefinitionFrame frame, ServiceDefinitionPayload definition, ManagedService current) {
        if (current != null) {
            process.stop(current);
            ServiceLogRequests.closeSink(current);
        }
        ManagedService managed = new ManagedService(definition);
        services.put(frame.serviceId(), managed);
        tombstones.remove(frame.serviceId());
        persist();
        reports.ack(frame, true, null);
        if (definition.autoStart()) {
            synchronized (managed) {
                managed.desired = ServiceDesiredState.RUNNING;
            }
            commands.execute(() -> process.start(managed, false));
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
        List<ManagedService> removed = new ArrayList<>();
        synchronized (services) {
            for (ManagedService managed : new ArrayList<>(services.values())) {
                String serviceId = managed.definition.serviceId();
                if (owned.contains(serviceId)) {
                    continue;
                }
                process.stop(managed);
                ServiceLogRequests.closeSink(managed);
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
        ManagedService managed;
        synchronized (services) {
            managed = services.get(frame.serviceId());
            if (managed == null) {
                reports.result(frame, false, null, "NO_DEFINITION");
                return;
            }
        }
        switch (frame.action()) {
            case START -> {
                synchronized (managed) {
                    managed.desired = ServiceDesiredState.RUNNING;
                    process.clearCrashes(managed);
                }
                boolean launched = process.start(managed, false);
                reports.result(frame, launched, managed.pid(), launched ? null : managed.lastError);
            }
            case STOP -> {
                process.stop(managed);
                reports.result(frame, true, null, null);
            }
            case RESTART -> {
                process.stop(managed);
                synchronized (managed) {
                    managed.desired = ServiceDesiredState.RUNNING;
                    process.clearCrashes(managed);
                }
                boolean launched = process.start(managed, false);
                reports.result(frame, launched, managed.pid(), launched ? null : managed.lastError);
            }
        }
    }

    void close() {
        closing = true;
        synchronized (services) {
            services.values().forEach(managed -> {
                process.stop(managed);
                ServiceLogRequests.closeSink(managed);
            });
        }
        restartTimer.shutdownNow();
        probeTimer.shutdownNow();
        commands.shutdownNow();
    }

    /** One log request: a tail reads the newest lines, a clear removes the files. */
    void logRequest(ServiceLogRequest frame) {
        logRequests.request(frame);
    }

    /** One atomic write of the definitions and tombstones; called under the services monitor. */
    private void persist() {
        if (!state.enabled()) {
            return;
        }
        List<ServiceDefinitionPayload> definitions = new ArrayList<>(services.size());
        for (ManagedService managed : services.values()) {
            definitions.add(managed.definition);
        }
        state.save(new ServiceStateStore.State(definitions, new LinkedHashMap<>(tombstones)));
    }
}
