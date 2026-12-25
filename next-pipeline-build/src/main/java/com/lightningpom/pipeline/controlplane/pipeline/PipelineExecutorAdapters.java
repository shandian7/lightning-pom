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

import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageExecution;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineTargetKind;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The narrow {@code Host} callbacks each collaborator asks for, expressed against the executor's collaborators
 * instead of the executor itself.
 *
 * <p>Extracted from {@code PipelineExecutorWiring} so the wiring file is construction order, not adapter
 * bodies. Every method forwards to the same collaborator the executor used to forward to, so behaviour is
 * unchanged; the callbacks only run after the executor's constructor has assigned every field.
 */
final class PipelineExecutorAdapters {

    private PipelineExecutorAdapters() {}

    static PipelineScriptFanoutDriver.Host scriptFanouts(PipelineExecutor host) {
        return new PipelineScriptFanoutDriver.Host() {
            @Override
            public PipelineStageRun stage(
                    PipelineRun run,
                    PipelineStageSnapshot definition,
                    String resolvedJson,
                    PipelineTargetKind targetKind,
                    UUID targetId,
                    String targetKey) {
                return host.rows.stage(run, definition, resolvedJson, targetKind, targetId, targetKey);
            }

            @Override
            public void observe(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage) {
                host.stageDispatcher.observe(run, definition, stage);
            }

            @Override
            public void execute(
                    PipelineRun run,
                    PipelineStageSnapshot definition,
                    PipelineStageRun stage,
                    Resolved resolved,
                    boolean graphMode) {
                host.stageDispatcher.execute(run, definition, stage, resolved, graphMode);
            }

            @Override
            public boolean finishStage(
                    PipelineRun run,
                    PipelineStageSnapshot definition,
                    PipelineStageRun stage,
                    PipelineStageStatus status,
                    String code,
                    String message,
                    String reason) {
                return host.finisher.finishStage(run, definition, stage, status, code, message, reason);
            }

            @Override
            public String writeJson(Object value) {
                return PipelinePayloads.writeStageConfig(value);
            }
        };
    }

    static PipelineNotificationDispatcher.Host notifications(PipelineExecutor host) {
        return new PipelineNotificationDispatcher.Host() {
            @Override
            public PipelineStageSnapshot definition(PipelineRun run, PipelineStageRun stage) {
                return host.rows.definition(run, stage);
            }

            @Override
            public boolean finishStage(
                    PipelineRun run,
                    PipelineStageSnapshot definition,
                    PipelineStageRun stage,
                    PipelineStageStatus status,
                    String code,
                    String message,
                    String reason) {
                return host.finisher.finishStage(run, definition, stage, status, code, message, reason);
            }

            @Override
            public void driveRun(PipelineRun run) {
                host.tickDriver.driveRun(run);
            }
        };
    }

    static PipelineStageDispatcher.Host stageDispatcher(PipelineExecutor host) {
        return new PipelineStageDispatcher.Host() {
            @Override
            public void drive() {
                host.tickDriver.drive();
            }

            @Override
            public void driveRun(PipelineRun run) {
                host.tickDriver.driveRun(run);
            }

            @Override
            public void startSubPipeline(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage) {
                host.subPipelines.startSubPipeline(run, definition, stage);
            }

            @Override
            public void observeSubPipeline(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage) {
                host.subPipelines.observeSubPipeline(run, definition, stage);
            }

            @Override
            public void link(
                    PipelineRun run,
                    PipelineStageRun stage,
                    UUID buildRunId,
                    UUID releaseBatchId,
                    UUID scriptRunId,
                    UUID commandRunId,
                    UUID notificationDeliveryId,
                    UUID runnerId,
                    UUID upstreamStageRunId) {
                host.launcher.link(
                        run,
                        stage,
                        buildRunId,
                        releaseBatchId,
                        scriptRunId,
                        commandRunId,
                        notificationDeliveryId,
                        runnerId,
                        upstreamStageRunId);
            }

            @Override
            public boolean finishStage(
                    PipelineRun run,
                    PipelineStageSnapshot definition,
                    PipelineStageRun stage,
                    PipelineStageStatus status,
                    String code,
                    String message,
                    String reason) {
                return host.finisher.finishStage(run, definition, stage, status, code, message, reason);
            }

            @Override
            public PipelineStageSnapshot definition(PipelineRun run, PipelineStageRun stage) {
                return host.rows.definition(run, stage);
            }

            @Override
            public PipelineDefinitionSnapshot definitionSnapshot(PipelineRun run) {
                return PipelinePayloads.definitionSnapshot(run);
            }

            @Override
            public String writeJson(Object value) {
                return PipelinePayloads.writeStageConfig(value);
            }
        };
    }

    static PipelineGraphInstanceManager.Host graphInstances(PipelineExecutor host) {
        return new PipelineGraphInstanceManager.Host() {
            @Override
            public void driveRun(PipelineRun run) {
                host.tickDriver.driveRun(run);
            }

            @Override
            public void createGraphTerminal(
                    PipelineRun run,
                    PipelineStageSnapshot definition,
                    PipelineStageStatus status,
                    String code,
                    String message,
                    String reason) {
                host.graphScheduler.createGraphTerminal(run, definition, status, code, message, reason);
            }

            @Override
            public PipelineStageRun graphAggregate(
                    PipelineRun run,
                    PipelineStageSnapshot definition,
                    PipelineStageStatus status,
                    String code,
                    String message,
                    String reason,
                    String matrixValuesJson,
                    Instant now) {
                return host.graphScheduler.graphAggregate(
                        run, definition, status, code, message, reason, matrixValuesJson, now);
            }

            @Override
            public PipelineStageRun stageAttempt(
                    PipelineRun run,
                    PipelineStageSnapshot definition,
                    String targetKey,
                    Resolved resolved,
                    int attempt,
                    Instant now,
                    PipelineStageExecution execution) {
                return host.rows.attempt(run, definition, targetKey, resolved, attempt, now, execution);
            }

            @Override
            public Resolved resolveGraph(
                    PipelineRun run, PipelineStageSnapshot definition, List<PipelineStageRun> existing) {
                return host.stageDispatcher.resolveGraph(run, definition, existing);
            }

            @Override
            public Map<String, Object> graphParameters(PipelineRun run) {
                return host.graphScheduler.graphParameters(run);
            }

            @Override
            public Set<String> ancestorKeys(PipelineDefinitionSnapshot snapshot, String stageKey) {
                return host.rows.ancestorKeys(snapshot, stageKey);
            }

            @Override
            public String graphConcurrencyKey(
                    PipelineRun run,
                    PipelineStageSnapshot definition,
                    Map<String, Object> matrixValues,
                    Map<String, Object> repeatValues) {
                return host.graphScheduler.graphConcurrencyKey(run, definition, matrixValues, repeatValues);
            }

            @Override
            public PipelineStageSnapshot definition(PipelineDefinitionSnapshot snapshot, String stageKey) {
                return PipelineGraphAdapters.stageDefinition(snapshot, stageKey);
            }

            @Override
            public boolean matchesOutputType(PipelineParameter.Type type, Object value) {
                return host.graphScheduler.matchesOutputType(type, value);
            }

            @Override
            public Map<String, Object> readJsonMap(String json) {
                return PipelinePayloads.readMap(json);
            }

            @Override
            public String writeJson(Object value) {
                return PipelinePayloads.writeStageConfig(value);
            }

            @Override
            public PipelineFeatures features() {
                return host.features();
            }

            @Override
            public Duration expressionTimeout() {
                return host.expressionTimeout();
            }
        };
    }
}
