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
package com.lightningpom.pipeline.core.usecase;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionQueries;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineDraft;
import com.lightningpom.pipeline.core.pipeline.PipelineGraphValidator;
import com.lightningpom.pipeline.core.pipeline.PipelineJson;
import com.lightningpom.pipeline.core.pipeline.PipelineParameterResolver;
import com.lightningpom.pipeline.core.pipeline.PipelineSimulation;
import com.lightningpom.pipeline.core.pipeline.PipelineSimulationPlanner;
import com.lightningpom.pipeline.core.pipeline.PipelineSimulationRequest;
import com.lightningpom.pipeline.core.pipeline.PipelineSimulationResult;
import com.lightningpom.pipeline.core.pipeline.PipelineSimulationStore;
import com.lightningpom.pipeline.core.pipeline.PipelineValidator;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Validates, predicts and persistently records a side-effect-free pipeline simulation. */
public final class SimulatePipelineUseCase {

    public static final Action ACTION = Action.MANAGE_PIPELINES;
    public static final String SIMULATE = "pipeline.simulate";
    private static final Duration RETENTION = Duration.ofHours(24);

    private final PipelineDefinitionQueries store;
    private final PipelineGraphValidator graphValidator;
    private final PipelineValidator definitionValidator;
    private final PipelineSimulationStore simulations;
    private final PipelineFeatures features;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;

    public SimulatePipelineUseCase(
            PipelineDefinitionQueries store,
            PipelineGraphValidator graphValidator,
            PipelineValidator definitionValidator,
            PipelineSimulationStore simulations,
            PipelineFeatures features,
            AuditRecorder audit,
            UnitOfWork unitOfWork) {
        this.store = store;
        this.graphValidator = graphValidator;
        this.definitionValidator = definitionValidator;
        this.simulations = simulations;
        this.features = features;
        this.audit = audit;
        this.unitOfWork = unitOfWork;
    }

    public PipelineSimulationResult simulate(
            Principal caller, TenantId tenant, UUID definitionId, PipelineSimulationRequest request, Instant now) {
        RoleBasedAuthorizer.require(caller, ACTION, tenant);
        PipelineDefinition definition = store.findDefinition(tenant.value(), definitionId)
                .orElseThrow(() -> new PipelineNotFoundException("pipeline " + definitionId + " not found"));
        PipelineDraft draft = new PipelineDraft(
                definition.name(),
                definition.description(),
                definition.enabled(),
                definition.stages().stream().map(PipelineDraft.Stage::from).toList(),
                definition.options());
        if (definition.options().formatVersion() == 2) {
            graphValidator.validate(tenant, draft, definition.id());
        } else {
            definitionValidator.validateDefinitions(tenant, definition.stages());
        }
        PipelineParameterResolver.Resolved parameters =
                PipelineParameterResolver.resolve(definition.options(), definition.id(), request.parameters());
        PipelineSimulationRequest resolved = new PipelineSimulationRequest(
                parameters.values(), request.statuses(), request.outputs(), request.dryRun());
        PipelineDefinitionSnapshot snapshot = PipelineDefinitionSnapshot.of(definition);
        PipelineSimulationPlanner.Result predicted = PipelineSimulationPlanner.plan(
                snapshot, resolved, now, ZoneId.systemDefault(), features, Duration.ofMillis(100));
        UUID simulationId = UUID.randomUUID();
        Instant expiresAt = now.plus(RETENTION);
        String requestJson = PipelineJson.writeValue(Map.of(
                "parameters", parameters.values(),
                "statuses", request.statuses(),
                "outputs", request.outputs(),
                "dryRun", request.dryRun()));
        String resultJson = PipelineJson.writeValue(resultMap(definitionId, predicted, request.dryRun()));
        int requestBytes = requestJson.getBytes(StandardCharsets.UTF_8).length;
        int resultBytes = resultJson.getBytes(StandardCharsets.UTF_8).length;
        if (requestBytes > 1024 * 1024 || resultBytes > 4 * 1024 * 1024) {
            throw new com.lightningpom.core.pipeline.PipelineLimitExceededException(
                    "simulation result exceeds its size limit");
        }
        unitOfWork.run(() -> {
            simulations.save(new PipelineSimulation(
                    tenant.value(), simulationId, definitionId, requestJson, resultJson, now, expiresAt));
            simulations.deleteExpired(now);
            audit.append(AuditEvent.of(
                    tenant,
                    caller.id(),
                    SIMULATE,
                    AuditTargets.PIPELINE + definitionId,
                    AuditDetails.of("definitionId", definitionId.toString(), "simulationId", simulationId.toString()),
                    now));
            return null;
        });
        return new PipelineSimulationResult(
                simulationId,
                definitionId,
                predicted.topologicalOrder(),
                predicted.readyWaves(),
                predicted.criticalPath(),
                predicted.conditionResults(),
                predicted.joinResults(),
                predicted.expectedConcurrencyPeak(),
                predicted.matrixInstances(),
                predicted.loopInstances(),
                predicted.warnings(),
                predicted.errors(),
                request.dryRun(),
                now,
                expiresAt);
    }

    private static Map<String, Object> resultMap(
            UUID definitionId, PipelineSimulationPlanner.Result result, boolean dryRun) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("definitionId", definitionId.toString());
        map.put("topologicalOrder", result.topologicalOrder());
        map.put("readyWaves", result.readyWaves());
        map.put("criticalPath", result.criticalPath());
        map.put("conditionResults", result.conditionResults());
        map.put("joinResults", result.joinResults());
        map.put("expectedConcurrencyPeak", result.expectedConcurrencyPeak());
        map.put("matrixInstances", result.matrixInstances());
        map.put("loopInstances", result.loopInstances());
        map.put("warnings", result.warnings());
        map.put("errors", result.errors());
        map.put("dryRun", dryRun);
        return map;
    }
}
