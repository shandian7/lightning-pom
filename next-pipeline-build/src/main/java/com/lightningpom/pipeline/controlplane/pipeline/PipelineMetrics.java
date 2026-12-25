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
package com.lightningpom.pipeline.controlplane.pipeline;

import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.pipeline.core.pipeline.PipelineChainEvent;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** The pipeline's required operational meters. Tags are enum names, never user-provided text. */
@Component
@ConditionalOnProperty(name = "lightningpom.pipeline.enabled", havingValue = "true", matchIfMissing = true)
public class PipelineMetrics {

    private static final String SCHEDULER_FAILURES = "pipeline_scheduler_failed_total";

    private final MeterRegistry registry;
    private final ConcurrentHashMap<String, AtomicInteger> gauges = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Counter> schedulerFailures = new ConcurrentHashMap<>();

    public PipelineMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void runFinished(PipelineRunStatus status, PipelineTriggerSource trigger) {
        Counter.builder("pipeline_run_total")
                .description("terminal pipeline runs")
                .tag("status", status.name())
                .tag("trigger", trigger.name())
                .register(registry)
                .increment();
    }

    public void subRunFinished(PipelineRunStatus status) {
        Counter.builder("pipeline_subrun_total")
                .description("terminal child pipeline runs")
                .tag("status", status.name())
                .register(registry)
                .increment();
    }

    public void crossTenantLinkApplied(PipelineRunStatus status) {
        Counter.builder("pipeline_cross_tenant_subrun_total")
                .description("cross-tenant child results applied to their parent stage")
                .tag("status", status.name())
                .register(registry)
                .increment();
    }

    public void crossTenantLinkRetried() {
        Counter.builder("pipeline_cross_tenant_replay_retry_total")
                .description("cross-tenant child result replays scheduled for retry")
                .register(registry)
                .increment();
    }

    public void crossTenantLinkFailed() {
        Counter.builder("pipeline_cross_tenant_replay_failed_total")
                .description("cross-tenant child result replays that exhausted their retries")
                .register(registry)
                .increment();
    }

    public void stageFinished(PipelineStageKind kind, PipelineStageStatus status, Duration elapsed) {
        Counter.builder("pipeline_stage_total")
                .description("terminal pipeline stages")
                .tag("kind", kind.name())
                .tag("status", status.name())
                .register(registry)
                .increment();
        Timer.builder("pipeline_stage_duration_seconds")
                .description("pipeline stage execution duration")
                .tag("kind", kind.name())
                .tag("status", status.name())
                .register(registry)
                .record(elapsed);
    }

    public void queueWaited(Duration elapsed) {
        Timer.builder("pipeline_queue_wait_seconds")
                .description("time between trigger and execution claim")
                .register(registry)
                .record(elapsed);
    }

    public void schedulerTick(Duration elapsed) {
        Timer.builder("pipeline_scheduler_tick_seconds")
                .description("pipeline scheduler sweep duration")
                .register(registry)
                .record(elapsed);
    }

    public void triggerEnqueued(Duration elapsed) {
        Timer.builder("pipeline_trigger_enqueue_seconds")
                .description("manual pipeline trigger enqueue duration")
                .register(registry)
                .record(elapsed);
    }

    public void cancelAckConverged(Duration elapsed) {
        Timer.builder("pipeline_cancel_ack_convergence_seconds")
                .description("time between cancellation request and agent acknowledgement")
                .register(registry)
                .record(elapsed);
    }

    public void queueDepth(UUID tenantId, int depth) {
        gauge("pipeline_queue_depth", "tenant", tenantId.toString(), depth);
    }

    public void concurrencyInUse(String scope, int value) {
        gauge("pipeline_concurrency_in_use", "scope", scope, value);
    }

    public void readyStages(int value) {
        gauge("pipeline_graph_ready_stages", "", "", value);
    }

    public void matrixInstances(String stageKey, int value) {
        gauge("pipeline_matrix_instances", "stage", stageKey, value);
    }

    public void graphBlocked(String reason) {
        Counter.builder("pipeline_graph_blocked_total")
                .description("pipeline graph blocked transitions")
                .tag("reason", reason)
                .register(registry)
                .increment();
    }

    public void retry(PipelineStageKind kind, String result) {
        Counter.builder("pipeline_retry_total")
                .description("pipeline stage retry outcomes")
                .tag("kind", kind.name())
                .tag("result", result)
                .register(registry)
                .increment();
    }

    public void approvalWaited(Duration elapsed) {
        Timer.builder("pipeline_approval_wait_seconds")
                .description("pipeline approval wait duration")
                .register(registry)
                .record(elapsed);
    }

    public void loopIteration(String stageKey) {
        Counter.builder("pipeline_loop_iterations")
                .description("controlled loop iterations")
                .tag("stage", stageKey)
                .register(registry)
                .increment();
    }

    public void chainDispatched(int depth, Duration latency) {
        DistributionSummary.builder("pipeline_chain_depth")
                .description("pipeline chain dispatch depth")
                .register(registry)
                .record(depth);
        Timer.builder("pipeline_chain_dispatch_latency_seconds")
                .description("pipeline chain dispatch latency")
                .register(registry)
                .record(latency);
    }

    public void expressionError() {
        Counter.builder("pipeline_expression_error_total")
                .description("pipeline expression evaluation failures")
                .register(registry)
                .increment();
    }

    public void leaseRecovered() {
        Counter.builder("pipeline_lease_recovered_total")
                .description("stale pipeline leases converged to abnormal")
                .register(registry)
                .increment();
    }

    public void chainEvent(PipelineChainEvent.State state, String reason) {
        Counter.builder("pipeline_chain_event_total")
                .description("pipeline chain dispatch events")
                .tag("state", state.name())
                .tag("reason", reason == null ? "-" : reason)
                .register(registry)
                .increment();
    }

    public void cancelAckTimedOut() {
        Counter.builder("pipeline_cancel_ack_timeout_total")
                .description("pipeline cancellations without a clean exit acknowledgement")
                .register(registry)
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
                                .description("pipeline scheduled passes that ended in an exception, by error type")
                                .register(registry))
                .increment();
    }

    private void gauge(String name, String tagKey, String tagValue, int value) {
        String key = name + "|" + tagKey + "|" + tagValue;
        AtomicInteger current = gauges.computeIfAbsent(key, ignored -> {
            AtomicInteger state = new AtomicInteger(value);
            Gauge.Builder<AtomicInteger> builder = Gauge.builder(name, state, AtomicInteger::doubleValue);
            if (!tagKey.isEmpty()) {
                builder.tag(tagKey, tagValue);
            }
            builder.register(registry);
            return state;
        });
        current.set(value);
    }
}
