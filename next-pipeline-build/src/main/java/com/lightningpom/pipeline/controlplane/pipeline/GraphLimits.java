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

import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRowRole;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Admission limits that decide whether one more graph stage may start on this tick. */
final class GraphLimits {

    private final PipelineStagePlanner planner;
    private final PipelineGraphInstanceManager graphInstances;
    private final GraphStageValues values;

    GraphLimits(PipelineStagePlanner planner, PipelineGraphInstanceManager graphInstances, GraphStageValues values) {
        this.planner = planner;
        this.graphInstances = graphInstances;
        this.values = values;
    }

    boolean canStartGraphStage(
            PipelineRun run,
            PipelineDefinitionSnapshot snapshot,
            PipelineStageSnapshot definition,
            List<PipelineStageRun> stageRuns,
            Set<UUID> starting,
            PipelineStageRun instance) {
        List<PipelineStageRun> running = stageRuns.stream()
                .filter(stage -> stage.rowRole() == PipelineStageRowRole.ATTEMPT
                        && (stage.status() == PipelineStageStatus.RUNNING || starting.contains(stage.id())))
                .toList();
        long runningKeys =
                running.stream().map(PipelineStageRun::stageKey).distinct().count();
        if (runningKeys >= snapshot.options().maxParallelStages()) {
            return false;
        }
        long runningInstances = running.stream()
                .filter(stage -> stage.execution().parentStageRunId() != null)
                .count();
        if (runningInstances >= snapshot.options().maxParallelInstances()) {
            return false;
        }
        if (definition.orchestration().repeat() != null
                && running.stream()
                                .filter(stage -> stage.stageKey().equals(definition.stageKey()))
                                .count()
                        >= definition.orchestration().repeat().maxParallel()) {
            return false;
        }
        if (!planner.stageCapacityAvailable(run)) {
            return false;
        }
        String key = instance == null
                ? values.graphConcurrencyKey(run, definition)
                : values.graphConcurrencyKey(
                        run,
                        definition,
                        graphInstances.instanceMatrixValues(instance),
                        graphInstances.instanceRepeatValues(instance));
        if (key != null) {
            return running.stream()
                    .noneMatch(stage -> key.equals(stage.execution().concurrencyKey()));
        }
        return true;
    }
}
