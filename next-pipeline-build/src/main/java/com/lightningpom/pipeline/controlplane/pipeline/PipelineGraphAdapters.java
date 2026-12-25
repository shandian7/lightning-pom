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
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineAdmissionStore;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageExecution;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The graph-side {@code Host} callbacks: sub-pipelines plus the scheduler's lifecycle, stage and policy ports,
 * expressed against the executor's collaborators. The dispatch-side adapters live in
 * {@link PipelineExecutorAdapters}; the split keeps both files below the class-size ceiling without changing
 * any callback target.
 */
final class PipelineGraphAdapters {

    private PipelineGraphAdapters() {}

    static PipelineSubPipelineCoordinator.Host subPipelines(PipelineExecutor host) {
        return new PipelineSubPipelineCoordinator.Host() {
            @Override
            public void execute(
                    PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage, Resolved resolved) {
                host.stageDispatcher.execute(run, definition, stage, resolved);
            }

            @Override
            public Resolved resolve(
                    PipelineRun run, PipelineStageSnapshot definition, List<PipelineStageRun> existing) {
                return host.stageDispatcher.resolve(run, definition, existing);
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
            public PipelineStageSnapshot definition(PipelineDefinitionSnapshot snapshot, String stageKey) {
                return stageDefinition(snapshot, stageKey);
            }

            @Override
            public PipelineDefinitionSnapshot definitionSnapshot(PipelineRun run) {
                return PipelinePayloads.definitionSnapshot(run);
            }

            @Override
            public Map<String, Object> graphParameters(PipelineRun run) {
                return host.graphScheduler.graphParameters(run);
            }

            @Override
            public Map<String, Map<String, Object>> graphOutputs(List<PipelineStageRun> aggregates) {
                return host.graphScheduler.graphOutputs(aggregates);
            }

            @Override
            public Set<String> ancestorKeys(PipelineDefinitionSnapshot snapshot, String stageKey) {
                return host.rows.ancestorKeys(snapshot, stageKey);
            }

            @Override
            public Map<String, Object> instanceMatrixValues(PipelineStageRun stage) {
                return host.graphInstances.instanceMatrixValues(stage);
            }

            @Override
            public Map<String, Object> instanceRepeatValues(PipelineStageRun stage) {
                return host.graphInstances.instanceRepeatValues(stage);
            }

            @Override
            public boolean matchesOutputType(PipelineParameter.Type type, Object value) {
                return host.graphScheduler.matchesOutputType(type, value);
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

    static PipelineGraphScheduler.RunLifecyclePort graphRunLifecycle(PipelineExecutor host) {
        return new PipelineGraphScheduler.RunLifecyclePort() {
            @Override
            public void driveRun(PipelineRun run) {
                host.tickDriver.driveRun(run);
            }

            @Override
            public void finishRun(PipelineRun run, PipelineRunStatus status, String code, String message) {
                host.finalizer.finish(run, status, code, message);
            }

            @Override
            public void finishRunSummary(
                    PipelineRun run, PipelineDefinitionSnapshot snapshot, List<PipelineStageRun> stages) {
                PipelineRunVerdictService.Verdict result = host.verdict.summarize(run, snapshot, stages);
                host.finalizer.finish(run, result.status(), result.errorCode(), result.errorMessage());
            }
        };
    }

    static PipelineGraphScheduler.StageExecutionPort graphStageExecution(PipelineExecutor host) {
        return new PipelineGraphScheduler.StageExecutionPort() {
            @Override
            public void execute(
                    PipelineRun run,
                    PipelineStageSnapshot definition,
                    PipelineStageRun stage,
                    Resolved resolved,
                    boolean advance) {
                host.stageDispatcher.execute(run, definition, stage, resolved, advance);
            }

            @Override
            public void observe(PipelineRun run, PipelineStageSnapshot definition, PipelineStageRun stage) {
                host.stageDispatcher.observe(run, definition, stage);
            }

            @Override
            public Resolved resolveGraph(
                    PipelineRun run, PipelineStageSnapshot definition, List<PipelineStageRun> existing) {
                return host.stageDispatcher.resolveGraph(run, definition, existing);
            }

            @Override
            public Resolved resolve(
                    PipelineRun run, PipelineStageSnapshot definition, List<PipelineStageRun> existing) {
                return host.stageDispatcher.resolve(run, definition, existing);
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
        };
    }

    static PipelineGraphScheduler.GraphPolicyPort graphPolicy(PipelineExecutor host) {
        return new PipelineGraphScheduler.GraphPolicyPort() {
            @Override
            public PipelineFeatures features() {
                return host.features();
            }

            @Override
            public Duration expressionTimeout() {
                return host.expressionTimeout();
            }

            @Override
            public PipelineAdmissionStore admission() {
                return host.admission();
            }

            @Override
            public int queueMaxDepth() {
                return host.queueMaxDepth();
            }
        };
    }

    static PipelineStageSnapshot stageDefinition(PipelineDefinitionSnapshot snapshot, String stageKey) {
        return snapshot.stages().stream()
                .filter(definition -> definition.stageKey().equals(stageKey))
                .findFirst()
                .orElse(null);
    }
}
