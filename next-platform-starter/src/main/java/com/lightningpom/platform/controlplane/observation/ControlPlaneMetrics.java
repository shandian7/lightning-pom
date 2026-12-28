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
package com.lightningpom.platform.controlplane.observation;

import com.lightningpom.core.observation.AuditGapCounter;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The process-local numbers this control plane publishes about its own work.
 *
 * <p>They live beside the operations page rather than on it. That page is a read of the database
 * ({@code ReadOpsSummaryUseCase}), so it can only report state that was written down; the connection a
 * machine currently holds, the command a thread is parked on and the transfer a driver is moving are all
 * facts about this process's memory that no row names. Micrometer's registry is the shape an external
 * monitor already knows how to scrape, and {@code /actuator/metrics} is where the same numbers become
 * readable without inventing a second JSON contract for the console.
 *
 * <p>Recording is one atomic increment on a pre-built meter: no lock, no I/O, no blocking, so a business
 * thread pays no more than it did before. Nothing here is a source of truth - a metric is sampled at scrape
 * time and a restart resets it, which is why the operations page keeps its own counts where the row is the
 * evidence.
 *
 * <p>The names are constants rather than string literals at every call site: {@code /actuator/metrics/<name>}
 * is the URL an operator is given, so the identifier is contract-shaped even though the endpoint is only
 * exposed to a signed-in operator.
 */
public final class ControlPlaneMetrics {

    /** Authenticated agent sessions this instance currently holds. */
    public static final String AGENT_SESSIONS_ACTIVE = "lightningpom.agent.sessions.active";

    /** Every transport open on the agent endpoint, including the ones still handshaking. */
    public static final String AGENT_CONNECTIONS_OPEN = "lightningpom.agent.connections.open";

    /** Sockets that ended, tagged by protocol close code and whether the peer had authenticated. */
    public static final String AGENT_SESSIONS_CLOSED = "lightningpom.agent.sessions.closed";

    /**
     * Agent frames this instance skipped instead of closing the session, tagged by why. An unknown code is
     * another peer's newer frame; a malformed body is one reply that could not be read. Neither is a reason
     * to end the machine's other work, but both are worth seeing on a dashboard.
     */
    public static final String AGENT_FRAMES_IGNORED = "lightningpom.agent.frames.ignored";

    /**
     * Scheduled passes that ended in an exception. Every {@code @Scheduled} method shares one scheduler, and
     * Spring's default handler only logs; this counter makes a repeatedly failing sweep visible before the
     * next pass, tagged by the exception type so a failing datasource is distinguishable from a bug.
     */
    public static final String SCHEDULER_FAILURES = "lightningpom.scheduler.failures";

    /** Dispatch calls handed to the command gateway, successful and failed alike. */
    public static final String COMMAND_DISPATCH = "lightningpom.command.dispatch";

    /** Dispatches that waited out their deadline; the process may still be running. */
    public static final String COMMAND_TIMED_OUT = "lightningpom.command.timed_out";

    /** Dispatches whose result frame never arrived although the machine said the command had ended. */
    public static final String COMMAND_RESULT_LOST = "lightningpom.command.result_lost";

    /** Dispatches whose agent had no live session, or whose socket died before the result. */
    public static final String COMMAND_UNREACHABLE = "lightningpom.command.unreachable";

    /** File transfers being driven right now, by direction. */
    public static final String TRANSFER_IN_FLIGHT = "lightningpom.transfer.in_flight";

    /** File transfers that finished and were acknowledged, by direction. */
    public static final String TRANSFER_COMPLETED = "lightningpom.transfer.completed";

    /** File transfers that ended any other way, by direction; the refusal itself keeps its own exception. */
    public static final String TRANSFER_FAILED = "lightningpom.transfer.failed";

    /** Audit rows this instance lost since startup; the same object the operations page reads. */
    public static final String AUDIT_GAPS = "lightningpom.audit.gaps";

    /** Anchor comparisons this instance made, tagged by what the newest one found. */
    public static final String AUDIT_ANCHOR_VERDICT = "lightningpom.audit.anchor.verdict";

    /** How old the newest anchor comparison is, in milliseconds; -1 when there has been none. */
    public static final String AUDIT_ANCHOR_AGE = "lightningpom.audit.anchor.age";

    /** 1 while this deployment keeps no outside witnesses, 0 while it does. */
    public static final String AUDIT_ANCHOR_DISABLED = "lightningpom.audit.anchor.disabled";

    /** Completed alert scans, one per scheduler pass that reached the evaluator. */
    public static final String ALERT_SCAN_PASSES = "lightningpom.alert.scan.passes";

    /** Tenants the evaluator claimed in those passes; the sum, not the current number of tenants. */
    public static final String ALERT_SCAN_TENANTS = "lightningpom.alert.scan.tenants";

    /** Average CPU across agents that sent a sample; NaN when none has. */
    public static final String AGENT_CPU_PERCENT = "lightningpom.agent.cpu.percent";

    /** Average used-memory ratio across agents that sent a sample. */
    public static final String AGENT_MEMORY_USED_RATIO = "lightningpom.agent.memory.used.ratio";

    /** Average used-disk ratio across agents that sent a sample. */
    public static final String AGENT_DISK_USED_RATIO = "lightningpom.agent.disk.used.ratio";

    /** Average one-minute load across agents that sent a sample. */
    public static final String AGENT_LOAD1 = "lightningpom.agent.load1";

    /** Average process count across agents that sent a sample. */
    public static final String AGENT_PROCESSES = "lightningpom.agent.processes";

    /** Sessions that have sent at least one sample, so a dashboard can tell "zero" from "nobody reported". */
    public static final String AGENT_METRICS_SAMPLES = "lightningpom.agent.metrics.samples";

    /** Internal /internal/** door checks, tagged by whether the peer presented an accepted token (P1-9). */
    public static final String INTERNAL_CALLS = "lightningpom.internal.calls";

    /** Authenticated internal calls refused by the per-caller rate ceiling. */
    public static final String INTERNAL_RATE_LIMITED = "lightningpom.internal.rate_limited";

    /** Server-sent event writes, tagged by whether the reader was still connected (P1-9). */
    public static final String SSE_STREAMS = "lightningpom.sse.streams";

    private static final String DIRECTION = "direction";

    /** The two directions a transfer can move in; the tag value is the lower-case name. */
    public enum TransferDirection {
        PUSH,
        PULL;

        String tag() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    private final MeterRegistry registry;
    private final Counter commandDispatch;
    private final Counter commandTimedOut;
    private final Counter commandResultLost;
    private final Counter commandUnreachable;
    private final Counter pushCompleted;
    private final Counter pullCompleted;
    private final Counter pushFailed;
    private final Counter pullFailed;
    private final Counter alertScanPasses;
    private final Counter alertScanTenants;
    private final Counter internalAccepted;
    private final Counter internalRejected;
    private final Counter internalRateLimited;
    private final Counter sseSent;
    private final Counter sseInterrupted;
    private final ConcurrentHashMap<String, Counter> anchorVerdicts = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Counter> ignoredFrames = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Counter> schedulerFailures = new ConcurrentHashMap<>();
    private final AtomicLong anchorAge = new AtomicLong(-1);
    private final AtomicInteger anchorDisabled = new AtomicInteger();
    private final AtomicInteger pushesInFlight = new AtomicInteger();
    private final AtomicInteger pullsInFlight = new AtomicInteger();

    public ControlPlaneMetrics(MeterRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry");
        this.commandDispatch = Counter.builder(COMMAND_DISPATCH)
                .description("command dispatches handed to the gateway")
                .register(registry);
        this.commandTimedOut = Counter.builder(COMMAND_TIMED_OUT)
                .description("command dispatches that waited out their deadline")
                .register(registry);
        this.commandResultLost = Counter.builder(COMMAND_RESULT_LOST)
                .description("command dispatches whose result frame never arrived")
                .register(registry);
        this.commandUnreachable = Counter.builder(COMMAND_UNREACHABLE)
                .description("command dispatches whose agent session was gone")
                .register(registry);
        this.pushCompleted = transferCounter(TransferDirection.PUSH, TRANSFER_COMPLETED, "push transfers published");
        this.pullCompleted = transferCounter(TransferDirection.PULL, TRANSFER_COMPLETED, "pull transfers published");
        this.pushFailed =
                transferCounter(TransferDirection.PUSH, TRANSFER_FAILED, "push transfers that did not finish");
        this.pullFailed =
                transferCounter(TransferDirection.PULL, TRANSFER_FAILED, "pull transfers that did not finish");
        this.alertScanPasses = Counter.builder(ALERT_SCAN_PASSES)
                .description("alert scans that reached the evaluator")
                .register(registry);
        this.alertScanTenants = Counter.builder(ALERT_SCAN_TENANTS)
                .description("tenants claimed by alert scans")
                .register(registry);
        this.internalAccepted = internalCounter("accepted", "internal calls with an accepted service token");
        this.internalRejected = internalCounter("rejected", "internal calls refused at the service-token door");
        this.internalRateLimited =
                Counter.builder(INTERNAL_RATE_LIMITED).description("rate limit").register(registry);
        this.sseSent = sseCounter("sent", "server-sent events written to a live reader");
        this.sseInterrupted = sseCounter("interrupted", "server-sent events whose reader had already gone");
        // The gauge holds the counter object, not the value: a scrape reads the number the drivers moved,
        // and the object lives as long as this process does.
        Gauge.builder(TRANSFER_IN_FLIGHT, pushesInFlight, AtomicInteger::get)
                .tag(DIRECTION, TransferDirection.PUSH.tag())
                .description("file transfers being driven right now")
                .register(registry);
        Gauge.builder(TRANSFER_IN_FLIGHT, pullsInFlight, AtomicInteger::get)
                .tag(DIRECTION, TransferDirection.PULL.tag())
                .description("file transfers being driven right now")
                .register(registry);
        Gauge.builder(AUDIT_ANCHOR_AGE, anchorAge, AtomicLong::get)
                .description("how old the newest anchor comparison is, in milliseconds")
                .register(registry);
        Gauge.builder(AUDIT_ANCHOR_DISABLED, anchorDisabled, AtomicInteger::get)
                .description("1 while this deployment keeps no outside witnesses, 0 while it does")
                .register(registry);
    }

    /**
     * Records one anchor comparison.
     *
     * <p>The tag is the verdict's own word, so the metric and the health endpoint speak one vocabulary: an
     * operator reading a dashboard and an operator reading the endpoint are reading the same names.
     */
    public void anchorCompared(String verdictTag) {
        anchorVerdicts
                .computeIfAbsent(
                        verdictTag,
                        tag -> Counter.builder(AUDIT_ANCHOR_VERDICT)
                                .tag("verdict", tag)
                                .description("anchor comparisons this instance made, by what the newest one found")
                                .register(registry))
                .increment();
    }

    /** How old the newest comparison is, in milliseconds; -1 when this instance has made none. */
    public void anchorAge(long ageMillis) {
        anchorAge.set(ageMillis);
    }

    /** Whether this deployment keeps no outside witnesses at all. */
    public void anchorDisabled(boolean disabled) {
        anchorDisabled.set(disabled ? 1 : 0);
    }

    /**
     * The same meters plus the one number that already existed as an object: {@code AuditGapCounter} is shared
     * with the dispatch use case, so the gauge reads the instance the loss was recorded on.
     */
    public ControlPlaneMetrics(MeterRegistry registry, AuditGapCounter auditGaps) {
        this(registry);
        Objects.requireNonNull(auditGaps, "auditGaps");
        Gauge.builder(AUDIT_GAPS, auditGaps, AuditGapCounter::count)
                .description("audit rows this instance lost since startup")
                .register(registry);
    }

    /**
     * The shape the delivery tests were built against: a private registry nobody scrapes. The numbers still
     * exist, so calling code needs no null branch; they simply have no reader.
     */
    public static ControlPlaneMetrics unrecorded() {
        return new ControlPlaneMetrics(new SimpleMeterRegistry());
    }

    /** One internal /internal/** call, accepted or refused at the service-token door. */
    public void internalCall(boolean accepted) {
        (accepted ? internalAccepted : internalRejected).increment();
    }

    /** One authenticated internal call refused by the per-caller rate ceiling. */
    public void internalRateLimited() {
        internalRateLimited.increment();
    }

    /** One server-sent event write, or one whose reader had already disconnected. */
    public void sseStream(boolean delivered) {
        (delivered ? sseSent : sseInterrupted).increment();
    }

    private Counter internalCounter(String outcome, String description) {
        return Counter.builder(INTERNAL_CALLS)
                .tag("outcome", outcome)
                .description(description)
                .register(registry);
    }

    private Counter sseCounter(String outcome, String description) {
        return Counter.builder(SSE_STREAMS)
                .tag("outcome", outcome)
                .description(description)
                .register(registry);
    }

    /** One completed scan pass and the tenants it claimed. */
    public void alertScan(int tenants) {
        alertScanPasses.increment();
        if (tenants > 0) {
            alertScanTenants.increment(tenants);
        }
    }

    /** One dispatch attempt, before the gateway decides whether a socket exists. */
    public void commandDispatch() {
        commandDispatch.increment();
    }

    public void commandTimedOut() {
        commandTimedOut.increment();
    }

    public void commandResultLost() {
        commandResultLost.increment();
    }

    public void commandUnreachable() {
        commandUnreachable.increment();
    }

    /**
     * One agent socket ended. The close code is what the protocol carries; the free-text reason is
     * peer-supplied and unbounded, so it stays on the single {@code AGENT_SESSION_CLOSED} log line rather than
     * becoming a tag an attacker can multiply.
     */
    public void sessionClosed(int closeStatus, boolean authenticated) {
        registry.counter(
                        AGENT_SESSIONS_CLOSED,
                        "status",
                        Integer.toString(closeStatus),
                        "authenticated",
                        Boolean.toString(authenticated))
                .increment();
    }

    /**
     * One agent frame this instance skipped instead of treating it as a session failure.
     *
     * <p>The tag is a fixed word chosen by the control plane, never peer text, so a hostile agent cannot
     * mint meters with arbitrary tag values.
     */
    public void frameIgnored(String reasonTag) {
        ignoredFrames
                .computeIfAbsent(
                        reasonTag,
                        tag -> Counter.builder(AGENT_FRAMES_IGNORED)
                                .tag("reason", tag)
                                .description("agent frames skipped without closing the session, by reason")
                                .register(registry))
                .increment();
    }

    /**
     * One scheduled pass that threw. The tag is the exception's simple name, a bounded vocabulary owned by
     * this build rather than peer text, so a noisy dependency cannot mint unbounded meters.
     */
    public void schedulerFailed(String failureTag) {
        schedulerFailures
                .computeIfAbsent(
                        failureTag,
                        tag -> Counter.builder(SCHEDULER_FAILURES)
                                .tag("error", tag)
                                .description("scheduled passes that ended in an exception, by error type")
                                .register(registry))
                .increment();
    }

    /** A transfer call entered a driver; paired with {@link #transferFinished}. */
    public void transferStarted(TransferDirection direction) {
        inFlight(direction).incrementAndGet();
    }

    /**
     * A transfer call left its driver, whether it published or not. Callers pair this with
     * {@link #transferStarted} in a {@code finally}, so a failed transfer still takes its share of the gauge
     * back out.
     */
    public void transferFinished(TransferDirection direction, boolean completed) {
        inFlight(direction).decrementAndGet();
        (completed ? completedCounter(direction) : failedCounter(direction)).increment();
    }

    private AtomicInteger inFlight(TransferDirection direction) {
        return switch (direction) {
            case PUSH -> pushesInFlight;
            case PULL -> pullsInFlight;
        };
    }

    private Counter completedCounter(TransferDirection direction) {
        return switch (direction) {
            case PUSH -> pushCompleted;
            case PULL -> pullCompleted;
        };
    }

    private Counter failedCounter(TransferDirection direction) {
        return switch (direction) {
            case PUSH -> pushFailed;
            case PULL -> pullFailed;
        };
    }

    private Counter transferCounter(TransferDirection direction, String name, String description) {
        return Counter.builder(name)
                .tag(DIRECTION, direction.tag())
                .description(description)
                .register(registry);
    }
}
