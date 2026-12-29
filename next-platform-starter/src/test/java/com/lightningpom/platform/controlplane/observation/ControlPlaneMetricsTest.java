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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.lightningpom.core.observation.AuditGapCounter;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * The recorder on its own, without a Spring context: every meter this process publishes is asserted by name,
 * tag and value, so a renamed meter or a dropped tag is a red here rather than a silently missing scrape.
 *
 * <p>The registry is a real {@link SimpleMeterRegistry} rather than a mock on purpose: what the operators'
 * endpoint will read is exactly what a real registry holds, and micrometer's lookup API is the same one the
 * meter names have to survive.
 */
class ControlPlaneMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    @Test
    void eachCommandOutcomeIsCountedUnderItsOwnName() {
        ControlPlaneMetrics metrics = new ControlPlaneMetrics(registry);

        metrics.commandDispatch();
        metrics.commandDispatch();
        metrics.commandTimedOut();
        metrics.commandResultLost();
        metrics.commandUnreachable();

        assertEquals(2.0, counter(ControlPlaneMetrics.COMMAND_DISPATCH));
        assertEquals(1.0, counter(ControlPlaneMetrics.COMMAND_TIMED_OUT));
        assertEquals(1.0, counter(ControlPlaneMetrics.COMMAND_RESULT_LOST));
        assertEquals(1.0, counter(ControlPlaneMetrics.COMMAND_UNREACHABLE));
    }

    @Test
    void aClosedSocketIsCountedByCloseCodeAndAuthentication() {
        ControlPlaneMetrics metrics = new ControlPlaneMetrics(registry);

        metrics.sessionClosed(1000, true);
        metrics.sessionClosed(1000, true);
        metrics.sessionClosed(1006, false);

        assertEquals(
                2.0,
                registry.get(ControlPlaneMetrics.AGENT_SESSIONS_CLOSED)
                        .tags("status", "1000", "authenticated", "true")
                        .counter()
                        .count());
        assertEquals(
                1.0,
                registry.get(ControlPlaneMetrics.AGENT_SESSIONS_CLOSED)
                        .tags("status", "1006", "authenticated", "false")
                        .counter()
                        .count());
    }

    @Test
    void aTransferIsInFlightUntilItFinishesAndThenCountsAsOneOutcome() {
        ControlPlaneMetrics metrics = new ControlPlaneMetrics(registry);

        metrics.transferStarted(ControlPlaneMetrics.TransferDirection.PUSH);
        metrics.transferStarted(ControlPlaneMetrics.TransferDirection.PUSH);
        metrics.transferStarted(ControlPlaneMetrics.TransferDirection.PULL);
        assertEquals(2.0, inFlight("push"));
        assertEquals(1.0, inFlight("pull"));

        metrics.transferFinished(ControlPlaneMetrics.TransferDirection.PUSH, true);
        metrics.transferFinished(ControlPlaneMetrics.TransferDirection.PULL, false);

        assertEquals(1.0, inFlight("push"), "the completed push is no longer in flight");
        assertEquals(0.0, inFlight("pull"), "the failed pull is no longer in flight");
        assertEquals(1.0, tagged(ControlPlaneMetrics.TRANSFER_COMPLETED, "push"));
        assertEquals(0.0, tagged(ControlPlaneMetrics.TRANSFER_FAILED, "push"));
        assertEquals(0.0, tagged(ControlPlaneMetrics.TRANSFER_COMPLETED, "pull"));
        assertEquals(1.0, tagged(ControlPlaneMetrics.TRANSFER_FAILED, "pull"));
    }

    @Test
    void theAuditGapGaugeReadsTheCounterTheDispatchUseCaseTicks() {
        AuditGapCounter gaps = new AuditGapCounter();
        new ControlPlaneMetrics(registry, gaps);

        assertEquals(0.0, gauge(ControlPlaneMetrics.AUDIT_GAPS));
        gaps.record();
        gaps.record();
        assertEquals(2.0, gauge(ControlPlaneMetrics.AUDIT_GAPS), "the gauge must read the shared object, not a copy");
    }

    @Test
    void anAlertScanCountsItsPassesAndClaimedTenants() {
        ControlPlaneMetrics metrics = new ControlPlaneMetrics(registry);

        metrics.alertScan(3);
        metrics.alertScan(0);

        assertEquals(2.0, counter(ControlPlaneMetrics.ALERT_SCAN_PASSES));
        assertEquals(3.0, counter(ControlPlaneMetrics.ALERT_SCAN_TENANTS));
    }

    @Test
    void everyPublishedMeterStaysInsideTheLabelContract() {
        ControlPlaneMetrics metrics = new ControlPlaneMetrics(registry, new AuditGapCounter());
        metrics.commandDispatch();
        metrics.commandTimedOut();
        metrics.commandResultLost();
        metrics.commandUnreachable();
        metrics.sessionClosed(1000, true);
        metrics.frameIgnored("unknown-type");
        metrics.schedulerFailed("QueryTimeoutException");
        metrics.transferStarted(ControlPlaneMetrics.TransferDirection.PUSH);
        metrics.transferFinished(ControlPlaneMetrics.TransferDirection.PULL, true);
        metrics.alertScan(1);
        metrics.internalCall(true);
        metrics.internalCall(false);
        metrics.internalRateLimited();
        metrics.sseStream(true);
        metrics.sseStream(false);

        Map<String, Set<String>> expected = new HashMap<>();
        expected.put(ControlPlaneMetrics.COMMAND_DISPATCH, Set.of());
        expected.put(ControlPlaneMetrics.COMMAND_TIMED_OUT, Set.of());
        expected.put(ControlPlaneMetrics.COMMAND_RESULT_LOST, Set.of());
        expected.put(ControlPlaneMetrics.COMMAND_UNREACHABLE, Set.of());
        expected.put(ControlPlaneMetrics.AGENT_SESSIONS_CLOSED, Set.of("status", "authenticated"));
        expected.put(ControlPlaneMetrics.AGENT_FRAMES_IGNORED, Set.of("reason"));
        expected.put(ControlPlaneMetrics.SCHEDULER_FAILURES, Set.of("error"));
        expected.put(ControlPlaneMetrics.TRANSFER_IN_FLIGHT, Set.of("direction"));
        expected.put(ControlPlaneMetrics.TRANSFER_COMPLETED, Set.of("direction"));
        expected.put(ControlPlaneMetrics.TRANSFER_FAILED, Set.of("direction"));
        expected.put(ControlPlaneMetrics.AUDIT_GAPS, Set.of());
        expected.put(ControlPlaneMetrics.ALERT_SCAN_PASSES, Set.of());
        expected.put(ControlPlaneMetrics.ALERT_SCAN_TENANTS, Set.of());
        expected.put(ControlPlaneMetrics.AUDIT_ANCHOR_VERDICT, Set.of("verdict"));
        expected.put(ControlPlaneMetrics.AUDIT_ANCHOR_AGE, Set.of());
        expected.put(ControlPlaneMetrics.AUDIT_ANCHOR_DISABLED, Set.of());
        expected.put(ControlPlaneMetrics.INTERNAL_CALLS, Set.of("outcome"));
        expected.put(ControlPlaneMetrics.INTERNAL_RATE_LIMITED, Set.of());
        expected.put(ControlPlaneMetrics.SSE_STREAMS, Set.of("outcome"));
        Set<String> forbidden = Set.of("tenant", "tenant_id", "user", "user_id", "agent", "agent_id");
        List<String> violations = new ArrayList<>();
        for (var meter : registry.getMeters()) {
            String name = meter.getId().getName();
            if (!name.startsWith("lightningpom.")) {
                continue;
            }
            Set<String> keys = meter.getId().getTags().stream().map(Tag::getKey).collect(Collectors.toSet());
            Set<String> allowed = expected.get(name);
            if (allowed == null) {
                violations.add(name + " is not in the contract");
            } else if (!allowed.containsAll(keys) || !keys.containsAll(allowed)) {
                violations.add(name + " has tags " + keys + " instead of " + allowed);
            }
            for (String key : keys) {
                if (forbidden.contains(key)) {
                    violations.add(name + " publishes high-cardinality label " + key);
                }
            }
        }
        if (!violations.isEmpty()) {
            throw new AssertionError("the metric label contract moved: " + violations);
        }
    }

    @Test
    void aFailingScheduledPassIsCountedByItsErrorType() {
        ControlPlaneMetrics metrics = new ControlPlaneMetrics(registry);

        metrics.schedulerFailed("QueryTimeoutException");
        metrics.schedulerFailed("QueryTimeoutException");
        metrics.schedulerFailed("IllegalStateException");

        assertEquals(
                2.0,
                registry.get(ControlPlaneMetrics.SCHEDULER_FAILURES)
                        .tag("error", "QueryTimeoutException")
                        .counter()
                        .count());
        assertEquals(
                1.0,
                registry.get(ControlPlaneMetrics.SCHEDULER_FAILURES)
                        .tag("error", "IllegalStateException")
                        .counter()
                        .count());
    }

    @Test
    void internalDoorAndSseOutcomesAreCountedWithBoundedLabels() {
        ControlPlaneMetrics metrics = new ControlPlaneMetrics(registry);

        metrics.internalCall(true);
        metrics.internalCall(true);
        metrics.internalCall(false);
        metrics.internalRateLimited();
        metrics.sseStream(true);
        metrics.sseStream(false);
        metrics.sseStream(false);

        assertEquals(
                2.0,
                registry.get(ControlPlaneMetrics.INTERNAL_CALLS)
                        .tag("outcome", "accepted")
                        .counter()
                        .count());
        assertEquals(
                1.0,
                registry.get(ControlPlaneMetrics.INTERNAL_CALLS)
                        .tag("outcome", "rejected")
                        .counter()
                        .count());
        assertEquals(1.0, counter(ControlPlaneMetrics.INTERNAL_RATE_LIMITED));
        assertEquals(
                1.0,
                registry.get(ControlPlaneMetrics.SSE_STREAMS)
                        .tag("outcome", "sent")
                        .counter()
                        .count());
        assertEquals(
                2.0,
                registry.get(ControlPlaneMetrics.SSE_STREAMS)
                        .tag("outcome", "interrupted")
                        .counter()
                        .count());
    }

    @Test
    void theUnrecordedShapeKeepsItsNumbersOutOfAnyRegistryAnOperatorCouldScrape() {
        SimpleMeterRegistry mine = new SimpleMeterRegistry();
        ControlPlaneMetrics.unrecorded().commandTimedOut();

        assertNull(mine.find(ControlPlaneMetrics.COMMAND_TIMED_OUT).counter(), "the unrecorded shape wrote somewhere");
    }

    private double counter(String name) {
        return registry.get(name).counter().count();
    }

    private double tagged(String name, String direction) {
        return registry.get(name).tag("direction", direction).counter().count();
    }

    private double inFlight(String direction) {
        return registry.get(ControlPlaneMetrics.TRANSFER_IN_FLIGHT)
                .tag("direction", direction)
                .gauge()
                .value();
    }

    private double gauge(String name) {
        return registry.get(name).gauge().value();
    }
}
