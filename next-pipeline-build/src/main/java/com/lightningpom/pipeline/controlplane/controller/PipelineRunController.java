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
package com.lightningpom.pipeline.controlplane.controller;

import static com.lightningpom.pipeline.controlplane.pipeline.view.PipelineRunViews.*;

import com.lightningpom.core.Uuids;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.Principal;
import com.lightningpom.pipeline.controlplane.pipeline.view.PipelineRunView;
import com.lightningpom.pipeline.controlplane.pipeline.view.PipelineRunViewAssembler;
import com.lightningpom.pipeline.controlplane.pipeline.view.PipelineRunViews.PipelineApprovalView;
import com.lightningpom.pipeline.controlplane.pipeline.view.PipelineStageView;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRetryAccepted;
import com.lightningpom.pipeline.core.usecase.DecidePipelineApprovalUseCase;
import com.lightningpom.pipeline.core.usecase.ManagePipelinesUseCase;
import com.lightningpom.pipeline.core.usecase.ReadPipelineRerunSourceUseCase;
import com.lightningpom.pipeline.core.usecase.RetryPipelineStageUseCase;
import com.lightningpom.pipeline.core.usecase.RunPipelineUseCase;
import com.lightningpom.pipeline.core.usecase.ViewPipelineUseCase;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Run timeline, cursor logs, artifact manifests/downloads, cancellation and rerun. */
@RestController
@RequestMapping("/api/v1/pipeline-runs")
@ConditionalOnProperty(name = "lightningpom.pipeline.enabled", havingValue = "true", matchIfMissing = true)
public class PipelineRunController {

    private final ViewPipelineUseCase view;
    private final ManagePipelinesUseCase definitions;
    private final RunPipelineUseCase runs;
    private final DecidePipelineApprovalUseCase approvalDecisions;
    private final RetryPipelineStageUseCase stageRetries;
    private final ReadPipelineRerunSourceUseCase rerunSources;
    private final PipelineRunViewAssembler views;
    private final Clock clock;

    public PipelineRunController(
            ViewPipelineUseCase view,
            ManagePipelinesUseCase definitions,
            RunPipelineUseCase runs,
            DecidePipelineApprovalUseCase approvalDecisions,
            RetryPipelineStageUseCase stageRetries,
            ReadPipelineRerunSourceUseCase rerunSources,
            PipelineRunViewAssembler views,
            Clock clock) {
        this.view = view;
        this.definitions = definitions;
        this.runs = runs;
        this.approvalDecisions = approvalDecisions;
        this.stageRetries = stageRetries;
        this.rerunSources = rerunSources;
        this.views = views;
        this.clock = clock;
    }

    @GetMapping
    public PageResult<PipelineRunListItemView> list(
            @AuthenticationPrincipal Principal caller,
            @RequestParam(name = "definitionId", required = false) String definitionId,
            @RequestParam(name = "status", required = false) PipelineRunStatus status,
            @RequestParam(name = "from", required = false) Long from,
            @RequestParam(name = "to", required = false) Long to,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        boolean details = PermissionContext.current() != null
                && PermissionContext.current().allows(Action.READ_PIPELINE_DETAILS);
        PageResult<PipelineRun> page = definitions.runs(
                caller,
                caller.tenant(),
                definitionId == null ? null : Uuids.repository(definitionId),
                status,
                from == null ? null : Instant.ofEpochMilli(from),
                to == null ? null : Instant.ofEpochMilli(to),
                PageRequest.of(current, size));
        return page.map(run -> views.listItem(run, details));
    }

    @GetMapping("/{runId}")
    public Object run(@AuthenticationPrincipal Principal caller, @PathVariable String runId) {
        ViewPipelineUseCase.RunAccess access = view.runAccess(caller, caller.tenant(), Uuids.repository(runId));
        if (!access.crossTenant()) {
            return views.runView(access.run());
        }
        return views.crossTenantRunView(access.run(), access);
    }

    @GetMapping("/{runId}/stages")
    public List<PipelineStageView> stages(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String runId,
            @RequestParam(name = "stageKey", required = false) String stageKey,
            @RequestParam(name = "includeAttempts", defaultValue = "true") boolean includeAttempts) {
        return views.stages(view.stages(caller, caller.tenant(), Uuids.repository(runId)), stageKey, includeAttempts);
    }

    @GetMapping("/{runId}/graph")
    public PipelineGraphView graph(@AuthenticationPrincipal Principal caller, @PathVariable String runId) {
        PipelineRun run = view.run(caller, caller.tenant(), Uuids.repository(runId));
        return views.graph(
                views.snapshotOf(run),
                view.stages(caller, caller.tenant(), run.id()),
                view.crossTenantChildren(caller, caller.tenant(), run.id()),
                clock.instant());
    }

    @GetMapping("/{runId}/stages/{stageRunId}/logs")
    public PipelineLogView logs(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String runId,
            @PathVariable String stageRunId,
            @RequestParam(name = "attempt", required = false) Integer attempt,
            @RequestParam(name = "afterSeq", defaultValue = "1") long afterSeq,
            @RequestParam(name = "limit", defaultValue = "200") int limit) {
        ViewPipelineUseCase.LogRead read = view.logs(
                caller,
                caller.tenant(),
                Uuids.repository(runId),
                Uuids.repository(stageRunId),
                attempt,
                afterSeq,
                limit);
        return views.logs(read, afterSeq, limit);
    }

    @PostMapping("/{runId}/stages/{stageRunId}/approve")
    public PipelineApprovalView approve(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String runId,
            @PathVariable String stageRunId,
            @RequestBody(required = false) DecideApproval body) {
        return decide(caller, runId, stageRunId, true, body);
    }

    @PostMapping("/{runId}/stages/{stageRunId}/reject")
    public PipelineApprovalView reject(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String runId,
            @PathVariable String stageRunId,
            @RequestBody(required = false) DecideApproval body) {
        return decide(caller, runId, stageRunId, false, body);
    }

    @PostMapping("/{runId}/approvals/{approvalId}/approve")
    public PipelineApprovalView approveById(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String runId,
            @PathVariable String approvalId,
            @RequestBody(required = false) DecideApproval body) {
        return decideById(caller, runId, approvalId, true, body);
    }

    @PostMapping("/{runId}/approvals/{approvalId}/reject")
    public PipelineApprovalView rejectById(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String runId,
            @PathVariable String approvalId,
            @RequestBody(required = false) DecideApproval body) {
        return decideById(caller, runId, approvalId, false, body);
    }

    private PipelineApprovalView decide(
            Principal caller, String runId, String stageRunId, boolean approved, DecideApproval body) {
        return views.approval(approvalDecisions.decide(
                caller,
                caller.tenant(),
                Uuids.repository(runId),
                Uuids.repository(stageRunId),
                approved,
                body == null ? null : body.comment(),
                clock.instant()));
    }

    private PipelineApprovalView decideById(
            Principal caller, String runId, String approvalId, boolean approved, DecideApproval body) {
        return views.approval(approvalDecisions.decideByApprovalId(
                caller,
                caller.tenant(),
                Uuids.repository(runId),
                Uuids.repository(approvalId),
                approved,
                body == null ? null : body.comment(),
                clock.instant()));
    }

    @PostMapping("/{runId}/pause")
    public PipelineRunView pause(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String runId,
            @RequestBody(required = false) PausePipeline body) {
        return PipelineRunResponses.pause(runs, views, clock, caller, runId, body);
    }

    @PostMapping("/{runId}/resume")
    public PipelineRunView resume(@AuthenticationPrincipal Principal caller, @PathVariable String runId) {
        return views.runView(runs.resume(caller, caller.tenant(), Uuids.repository(runId), clock.instant()));
    }

    @PostMapping("/{runId}/retry")
    public ResponseEntity<PipelineRerunAccepted> retry(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String runId,
            @RequestBody(required = false) RerunPipeline body) {
        return PipelineRunResponses.retry(runs, views, rerunSources, clock, caller, runId, body);
    }

    @PostMapping("/{runId}/stages/{stageRunId}/retry")
    public ResponseEntity<PipelineStageRetryAccepted> retryStage(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String runId,
            @PathVariable String stageRunId,
            @RequestBody RetryStage body) {
        return PipelineRunResponses.retryStage(stageRetries, clock, caller, runId, stageRunId, body);
    }

    @PostMapping("/{runId}/cancel")
    public ResponseEntity<PipelineCancelView> cancel(
            @AuthenticationPrincipal Principal caller, @PathVariable String runId) {
        return PipelineRunResponses.cancel(runs, views, clock, caller, runId);
    }

    @PostMapping("/{runId}/rerun")
    public ResponseEntity<PipelineRerunAccepted> rerun(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String runId,
            @RequestBody(required = false) RerunPipeline body) {
        return PipelineRunResponses.accepted(
                runs, views, clock, caller, rerunSources.read(caller, Uuids.repository(runId)), body);
    }
}
