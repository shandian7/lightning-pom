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

import static com.lightningpom.pipeline.controlplane.controller.PipelineApiSupport.*;

import com.lightningpom.core.Uuids;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.Principal;
import com.lightningpom.pipeline.controlplane.pipeline.PipelineMetrics;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionRevision;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineRunPage;
import com.lightningpom.pipeline.core.pipeline.PipelineSimulationRequest;
import com.lightningpom.pipeline.core.pipeline.PipelineSimulationResult;
import com.lightningpom.pipeline.core.pipeline.PipelineStartResult;
import com.lightningpom.pipeline.core.usecase.ManagePipelinesUseCase;
import com.lightningpom.pipeline.core.usecase.RunPipelineUseCase;
import com.lightningpom.pipeline.core.usecase.SimulatePipelineUseCase;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** Pipeline revisions, simulations and run launch/history, split from PipelineController to keep it a router. */
@RestController
@RequestMapping("/api/v1/pipelines")
@ConditionalOnProperty(name = "lightningpom.pipeline.enabled", havingValue = "true", matchIfMissing = true)
public class PipelineRevisionController {

    private final ManagePipelinesUseCase definitions;
    private final RunPipelineUseCase runs;
    private final SimulatePipelineUseCase simulations;
    private final PipelineFeatures features;
    private final Clock clock;
    private final PipelineMetrics metrics;
    private final ObjectMapper mapper = new ObjectMapper();

    public PipelineRevisionController(
            ManagePipelinesUseCase definitions,
            RunPipelineUseCase runs,
            SimulatePipelineUseCase simulations,
            PipelineFeatures features,
            Clock clock,
            PipelineMetrics metrics) {
        this.definitions = definitions;
        this.runs = runs;
        this.simulations = simulations;
        this.features = features;
        this.clock = clock;
        this.metrics = metrics;
    }

    @GetMapping("/{id}/revisions")
    public PageResult<PipelineRevisionView> revisions(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String id,
            @RequestParam(name = "beforeVersion", required = false) Long beforeVersion,
            @RequestParam(name = "current", required = false) Integer current,
            @RequestParam(name = "size", required = false) Integer size) {
        return definitions
                .revisions(caller, caller.tenant(), Uuids.repository(id), beforeVersion, PageRequest.of(current, size))
                .map(revision -> revisionView(revision, mapper));
    }

    @GetMapping("/{id}/revisions/{version}")
    public PipelineRevisionView revision(
            @AuthenticationPrincipal Principal caller, @PathVariable String id, @PathVariable int version) {
        return revisionView(definitions.revision(caller, caller.tenant(), Uuids.repository(id), version), mapper);
    }

    @PostMapping("/{id}/revisions/{version}/restore")
    public ResponseEntity<PipelineDefinitionView> restoreRevision(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String id,
            @PathVariable int version,
            @RequestBody(required = false) RestorePipelineRevision body) {
        PipelineDefinitionRevision revision =
                definitions.revision(caller, caller.tenant(), Uuids.repository(id), version);
        PipelineDefinitionSnapshot snapshot;
        try {
            snapshot = mapper.readValue(revision.definitionJson(), PipelineDefinitionSnapshot.class);
        } catch (JacksonException invalid) {
            throw new IllegalStateException("stored pipeline revision is invalid", invalid);
        }
        PipelineDefinition restored = definitions.restore(
                caller,
                caller.tenant(),
                Uuids.repository(id),
                snapshot,
                body == null ? null : body.name(),
                body == null ? null : body.changeSummary(),
                clock.instant());
        return ResponseEntity.created(URI.create("/api/v1/pipelines/" + restored.id()))
                .body(definitionView(restored, features.graphEditor()));
    }

    @PostMapping("/{id}/simulate")
    public PipelineSimulationView simulate(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String id,
            @RequestBody(required = false) SimulatePipeline body) {
        requireGraphEditor(features);
        PipelineSimulationResult result = simulations.simulate(
                caller,
                caller.tenant(),
                Uuids.repository(id),
                new PipelineSimulationRequest(
                        body == null ? null : body.parameters(),
                        body == null ? null : body.statuses(),
                        body == null ? null : body.outputs(),
                        body != null && Boolean.TRUE.equals(body.dryRun())),
                clock.instant());
        return new PipelineSimulationView(
                result.simulationId(),
                result.definitionId(),
                result.topologicalOrder(),
                result.readyWaves(),
                result.criticalPath(),
                result.conditionResults(),
                result.joinResults(),
                result.expectedConcurrencyPeak(),
                result.matrixInstances(),
                result.loopInstances(),
                result.warnings(),
                result.errors(),
                result.dryRun(),
                result.createdAt().toEpochMilli(),
                result.expiresAt().toEpochMilli());
    }

    @PostMapping("/{id}/upgrade-format")
    public PipelineDefinitionDraftView upgradeFormat(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String id,
            @RequestBody UpgradePipelineFormat body) {
        if (body == null || body.toVersion() == null) {
            throw new IllegalArgumentException("toVersion is required");
        }
        return draftView(definitions.upgradeFormat(
                caller, caller.tenant(), Uuids.repository(id), body.toVersion(), clock.instant()));
    }

    @PostMapping("/{id}/runs")
    public ResponseEntity<PipelineRunAccepted> start(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String id,
            @RequestBody(required = false) StartPipelineRun body) {
        if (body == null || !"MANUAL".equals(body.triggerSource())) {
            throw new IllegalArgumentException("triggerSource must be MANUAL");
        }
        boolean dryRun = body != null && Boolean.TRUE.equals(body.dryRun());
        Instant started = clock.instant();
        PipelineStartResult result;
        try {
            result = dryRun
                    ? runs.startDryRun(
                            caller,
                            caller.tenant(),
                            Uuids.repository(id),
                            body.parameters(),
                            body.priority() == null ? 5 : body.priority(),
                            body.idempotencyKey(),
                            started)
                    : runs.start(
                            caller,
                            caller.tenant(),
                            Uuids.repository(id),
                            body.parameters(),
                            body.priority() == null ? 5 : body.priority(),
                            body.idempotencyKey(),
                            started);
        } finally {
            metrics.triggerEnqueued(Duration.between(started, clock.instant()));
        }
        return ResponseEntity.status(result.replayed() ? HttpStatus.OK : HttpStatus.ACCEPTED)
                .location(URI.create("/api/v1/pipeline-runs/" + result.run().id()))
                .body(new PipelineRunAccepted(result.run().id()));
    }

    @GetMapping("/{id}/runs")
    public PipelineRunHistoryView history(
            @AuthenticationPrincipal Principal caller,
            @PathVariable String id,
            @RequestParam(name = "beforeRunNo", required = false) Long beforeRunNo,
            @RequestParam(name = "limit", defaultValue = "20") int limit) {
        PipelineRunPage page = definitions.history(caller, caller.tenant(), Uuids.repository(id), beforeRunNo, limit);
        boolean details = PermissionContext.current() != null
                && PermissionContext.current().allows(Action.READ_PIPELINE_DETAILS);
        List<PipelineRunSummaryView> records = page.records().stream()
                .map(run -> new PipelineRunSummaryView(
                        details ? run.id() : null,
                        run.runNo(),
                        run.status(),
                        run.triggerSource(),
                        millis(run.startedAt()),
                        millis(run.endedAt())))
                .toList();
        return new PipelineRunHistoryView(records, page.nextBeforeRunNo());
    }
}
