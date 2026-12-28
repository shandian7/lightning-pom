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

import com.lightningpom.agent.exec.ExecutionPolicy;
import com.lightningpom.agent.file.ServiceLogStore;
import com.lightningpom.protocol.ServiceActualState;
import com.lightningpom.protocol.ServiceDesiredState;
import com.lightningpom.protocol.ServiceHealth;
import com.lightningpom.protocol.ServiceRestartPolicy;
import com.lightningpom.protocol.ServiceRuntimeReport;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * The process half of the supervisor: launch, stop, exit handling, crash window, probe verdicts and the restart
 * ladder. A crash restarts per the definition's policy; a sliding window that reaches its threshold stops the
 * service in {@code FAILED} until a manual start/restart clears it.
 *
 * <p>Every wait on a child happens outside its monitor: MonitorBlockingInventoryTest refuses a blocking wait that
 * could pin a virtual-thread carrier, and the onExit callback needs the same lock to publish.
 */
final class ServiceProcessSupervisor {

    private final ServiceSupervision supervision;
    private final ScheduledExecutorService restartTimer;
    private final ExecutorService commands;
    private final Map<String, ManagedService> services;
    private final ServiceLogStore logs;
    private final ExecutionPolicy policy;
    private final ServiceReports reports;
    private final BooleanSupplier closing;

    ServiceProcessSupervisor(
            ServiceSupervision supervision,
            ScheduledExecutorService restartTimer,
            ExecutorService commands,
            Map<String, ManagedService> services,
            ServiceLogStore logs,
            ExecutionPolicy policy,
            ServiceReports reports,
            BooleanSupplier closing) {
        this.supervision = supervision;
        this.restartTimer = restartTimer;
        this.commands = commands;
        this.services = services;
        this.logs = logs;
        this.policy = policy;
        this.reports = reports;
        this.closing = closing;
    }

    /** One scan a second; each service is asked no more often than its own interval. */
    void probeDue() {
        if (closing.getAsBoolean()) {
            return;
        }
        long now = System.currentTimeMillis();
        var probe = new ArrayList<ManagedService>();
        synchronized (services) {
            for (ManagedService managed : services.values()) {
                if (managed.actual != ServiceActualState.RUNNING
                        || !managed.definition.probe().enabled()) {
                    continue;
                }
                if (now >= managed.nextProbeAt) {
                    managed.nextProbeAt = now + managed.definition.probe().intervalSeconds() * 1_000L;
                    probe.add(managed);
                }
            }
        }
        for (ManagedService managed : probe) {
            commands.execute(() -> probe(managed));
        }
    }

    boolean start(ManagedService managed, boolean supervisorRestart) {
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
                    ServiceLogRequests.openSink(logs, managed);
                }
                ServiceLogRequests.pump(commands, managed.process.getInputStream(), managed);
                ServiceLogRequests.pump(commands, managed.process.getErrorStream(), managed);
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
                ManagedService watched = managed;
                managed.process.onExit().thenAccept(process -> ended(watched, process.exitValue()));
                reports.report(managed);
                return true;
            } catch (IOException | RuntimeException failure) {
                managed.process = null;
                crash(managed, null, ServiceReports.reason(failure));
                return false;
            }
        }
    }

    void stop(ManagedService managed) {
        Process process;
        synchronized (managed) {
            managed.desired = ServiceDesiredState.STOPPED;
            cancelPendingRestart(managed);
            if (managed.process == null || !managed.process.isAlive()) {
                managed.actual = ServiceActualState.STOPPED;
                resetHealth(managed);
                reports.report(managed);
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
                reports.report(managed);
            }
        }
    }

    void ended(ManagedService managed, int exitCode) {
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
                reports.report(managed);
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
                reports.report(managed);
                return;
            }
            managed.actual = ServiceActualState.STARTING;
            long delay = failure
                    ? supervision.delayFor(managed.backoffIndex)
                    : supervision.backoffMillis()[0];
            if (failure) {
                managed.backoffIndex++;
            }
            reports.report(managed);
            scheduleRestart(managed, delay);
        }
    }

    /** A launch that never produced a process is a crash too: it counts in the window and backs off like one. */
    private void crash(ManagedService managed, Integer exitCode, String error) {
        resetHealth(managed);
        managed.exitCode = exitCode;
        managed.lastError = error;
        addCrash(managed);
        boolean restart = managed.definition.restartPolicy() != ServiceRestartPolicy.NEVER;
        if (!restart || managed.crashes.size() >= supervision.crashThreshold()) {
            managed.actual = ServiceActualState.FAILED;
            reports.report(managed);
            return;
        }
        managed.actual = ServiceActualState.STARTING;
        long delay = supervision.delayFor(managed.backoffIndex);
        managed.backoffIndex++;
        reports.report(managed);
        scheduleRestart(managed, delay);
    }

    /**
     * Probe-failure restart (P2#16). This is the one place the monitor acts instead of reporting: a service
     * whose probe crossed its failure threshold is restarted under the definition's own policy, and the same
     * crash window caps how often. NEVER means the operator asked the platform to observe only, and a service
     * that already burned its crash budget goes FAILED for a human - the supervisor does not fight a crash loop.
     */
    private void autoRestart(ManagedService managed) {
        synchronized (managed) {
            if (closing.getAsBoolean()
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
                reports.report(managed);
                return;
            }
        }
        stop(managed);
        synchronized (managed) {
            managed.desired = ServiceDesiredState.RUNNING;
            managed.actual = ServiceActualState.STARTING;
        }
        start(managed, true);
    }

    /**
     * Applies one verdict. Only a state change is reported; a probe that fails while the service is already
     * UNHEALTHY updates the reason in memory and waits for the next report, so a down service does not turn
     * into a frame per interval.
     */
    private void probe(ManagedService managed) {
        ServiceProbeRunner.Outcome outcome;
        try {
            outcome = ServiceProbeRunner.probe(managed.definition.probe());
        } catch (RuntimeException failure) {
            outcome = new ServiceProbeRunner.Outcome(false, failure.getClass().getSimpleName());
        }
        boolean tripped = false;
        synchronized (managed) {
            if (closing.getAsBoolean() || managed.actual != ServiceActualState.RUNNING) {
                return;
            }
            if (outcome.healthy()) {
                boolean changed = managed.health != ServiceHealth.HEALTHY || managed.probeError != null;
                managed.health = ServiceHealth.HEALTHY;
                managed.probeFailures = 0;
                managed.probeError = null;
                if (changed) {
                    reports.report(managed);
                }
                return;
            }
            managed.probeFailures++;
            managed.probeError = outcome.detail();
            if (managed.probeFailures >= managed.definition.probe().failureThreshold()
                    && managed.health != ServiceHealth.UNHEALTHY) {
                managed.health = ServiceHealth.UNHEALTHY;
                reports.report(managed);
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

    private void restartIfWanted(ManagedService managed) {
        synchronized (managed) {
            managed.pendingRestart = null;
            if (closing.getAsBoolean()
                    || managed.desired != ServiceDesiredState.RUNNING
                    || managed.actual == ServiceActualState.FAILED
                    || (managed.process != null && managed.process.isAlive())) {
                return;
            }
        }
        start(managed, true);
    }

    private void scheduleRestart(ManagedService managed, long delayMillis) {
        managed.pendingRestart = restartTimer.schedule(
                () -> commands.execute(() -> restartIfWanted(managed)), delayMillis, TimeUnit.MILLISECONDS);
    }

    private void cancelPendingRestart(ManagedService managed) {
        ScheduledFuture<?> pending = managed.pendingRestart;
        if (pending != null) {
            pending.cancel(false);
            managed.pendingRestart = null;
        }
    }

    private void addCrash(ManagedService managed) {
        long now = System.currentTimeMillis();
        managed.crashes.addLast(now);
        while (!managed.crashes.isEmpty() && now - managed.crashes.peekFirst() > supervision.crashWindowMillis()) {
            managed.crashes.removeFirst();
        }
        while (managed.crashes.size() > ServiceRuntimeReport.MAX_CRASH_TIMESTAMPS) {
            managed.crashes.removeFirst();
        }
    }

    void clearCrashes(ManagedService managed) {
        managed.crashes.clear();
        managed.backoffIndex = 0;
    }

    /** A service that is not running has no health claim; the next probe starts from UNKNOWN again. */
    private static void resetHealth(ManagedService managed) {
        managed.health = ServiceHealth.UNKNOWN;
        managed.probeFailures = 0;
        managed.probeError = null;
    }
}
