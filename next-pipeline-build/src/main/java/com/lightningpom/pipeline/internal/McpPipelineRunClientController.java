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
package com.lightningpom.pipeline.internal;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Principal;
import com.lightningpom.pipeline.controlplane.pipeline.view.PipelineRunView;
import com.lightningpom.pipeline.controlplane.pipeline.view.PipelineRunViewAssembler;
import com.lightningpom.pipeline.controlplane.pipeline.view.PipelineRunViews.PipelineLogView;
import com.lightningpom.pipeline.core.pipeline.PipelineCancelResultView;
import com.lightningpom.pipeline.core.usecase.RunPipelineUseCase;
import com.lightningpom.pipeline.core.usecase.ViewPipelineUseCase;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The pipeline runs the MCP tools expose.
 *
 * <p>Reading a run, tailing a stage's log, starting a definition and cancelling a running one: the four
 * questions a tool asks on somebody's behalf, answered by the service that owns the runs.
 */
@RestController
@RequestMapping("/internal/mcp-pipeline-run-client")
public class McpPipelineRunClientController {

    private final ViewPipelineUseCase view;
    private final RunPipelineUseCase runs;
    private final PipelineRunViewAssembler views;
    private final Clock clock;

    public McpPipelineRunClientController(
            ViewPipelineUseCase view, RunPipelineUseCase runs, PipelineRunViewAssembler views, Clock clock) {
        this.view = view;
        this.runs = runs;
        this.views = views;
        this.clock = clock;
    }

    /** One pipeline run, with the caller's access to it decided by this service. */
    @PostMapping("/view-run")
    public PipelineRunView viewRun(@RequestBody ViewRequest request) {
        TenantId tenant = InternalCaller.tenant(request.tenantId());
        Principal caller = InternalCaller.principal(request.callerId(), tenant);
        UUID runId = InternalCaller.id(request.runId(), "runId");
        return InternalCaller.call(() -> views.runView(view.run(caller, tenant, runId)));
    }

    /** The tail of one pipeline stage's log. */
    @PostMapping("/tail-stage-log")
    public PipelineLogView tailStageLog(@RequestBody LogRequest request) {
        TenantId tenant = InternalCaller.tenant(request.tenantId());
        Principal caller = InternalCaller.principal(request.callerId(), tenant);
        UUID runId = InternalCaller.id(request.runId(), "runId");
        UUID stageRunId = InternalCaller.id(request.stageRunId(), "stageRunId");
        long afterSeq = request.afterSeq() == null ? 1L : request.afterSeq();
        int limit = request.limit() == null ? 200 : request.limit();
        return InternalCaller.call(
                () -> views.logs(view.logs(caller, tenant, runId, stageRunId, afterSeq, limit), afterSeq, limit));
    }

    /** Starts one pipeline definition. */
    @PostMapping("/start-run")
    public RunAccepted startRun(@RequestBody StartRequest request) {
        TenantId tenant = InternalCaller.tenant(request.tenantId());
        Principal caller = InternalCaller.principal(request.callerId(), tenant);
        UUID definitionId = InternalCaller.id(request.definitionId(), "definitionId");
        Map<String, Object> parameters = request.parameters() == null ? Map.of() : request.parameters();
        int priority = request.priority() == null ? 5 : request.priority();
        Instant now = request.now() == null ? clock.instant() : InternalCaller.instant(request.now());
        var result = InternalCaller.call(
                () -> runs.start(caller, tenant, definitionId, parameters, priority, request.idempotencyKey(), now));
        return new RunAccepted(result.run().id(), result.replayed());
    }

    /** Cancels one running pipeline. */
    @PostMapping("/cancel-run")
    public CancelAccepted cancelRun(@RequestBody CancelRequest request) {
        TenantId tenant = InternalCaller.tenant(request.tenantId());
        Principal caller = InternalCaller.principal(request.callerId(), tenant);
        UUID runId = InternalCaller.id(request.runId(), "runId");
        Instant now = request.now() == null ? clock.instant() : InternalCaller.instant(request.now());
        PipelineCancelResultView result = InternalCaller.call(() -> runs.cancel(caller, tenant, runId, now));
        return new CancelAccepted(
                result.outcome().name(), result.runId(), result.status().name());
    }

    /** The read's request: who asks, which tenant and which run. */
    public record ViewRequest(String callerId, String tenantId, String runId) {}

    /** The log read's request: who asks, which run and which stage of it. */
    public record LogRequest(
            String callerId, String tenantId, String runId, String stageRunId, Long afterSeq, Integer limit) {}

    /** The start's request: who asks, which definition, with which parameters. */
    public record StartRequest(
            String callerId,
            String tenantId,
            String definitionId,
            Map<String, Object> parameters,
            Integer priority,
            String idempotencyKey,
            String now) {}

    /** The cancel's request: who asks, which tenant and which run. */
    public record CancelRequest(String callerId, String tenantId, String runId, String now) {}

    /** The answer to a start: the run that was created, and whether it was a replay of an earlier one. */
    public record RunAccepted(UUID runId, boolean replayed) {}

    /** The answer to a cancel: what the cancellation did, and the run it was asked about. */
    public record CancelAccepted(String outcome, UUID runId, String status) {}
}
