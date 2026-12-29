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
package com.lightningpom.pipeline.core.pipeline;

import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineDependency;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineFormatUnsupportedException;
import com.lightningpom.core.pipeline.PipelineJoin;
import com.lightningpom.core.pipeline.PipelineStageKind;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Produces the explicit, non-persistent v1-to-v2 draft returned by the upgrade endpoint. */
public final class PipelineFormatUpgrader {

    private PipelineFormatUpgrader() {}

    public static PipelineDraft upgrade(PipelineDefinition source) {
        if (source == null || source.options().formatVersion() != 1) {
            throw new PipelineFormatUnsupportedException("only formatVersion=1 can be upgraded to 2");
        }
        List<PipelineStageDefinition> ordered = source.stages().stream()
                .filter(PipelineStageDefinition::enabled)
                .sorted(Comparator.comparingInt(PipelineStageDefinition::positionIndex))
                .toList();
        int lastNonFinalizer = ordered.stream()
                .filter(stage -> stage.runIf() == PipelineRunIf.ON_SUCCESS)
                .mapToInt(PipelineStageDefinition::positionIndex)
                .max()
                .orElse(-1);
        if (ordered.stream()
                .anyMatch(stage ->
                        stage.runIf() != PipelineRunIf.ON_SUCCESS && stage.positionIndex() <= lastNonFinalizer)) {
            throw new PipelineGraphInvalidException("all finalizers must follow non-finalizer stages before upgrade");
        }
        List<PipelineDraft.Stage> stages = new ArrayList<>();
        List<String> frontier = List.of();
        for (int index = 0; index < ordered.size(); ) {
            PipelineStageDefinition first = ordered.get(index);
            if (first.runIf() != PipelineRunIf.ON_SUCCESS) {
                stages.add(upgradeStage(first, List.of()));
                index++;
                continue;
            }
            int end = parallelGroupEnd(ordered, index);
            List<String> groupKeys = new ArrayList<>();
            for (int cursor = index; cursor < end; cursor++) {
                PipelineStageDefinition stage = ordered.get(cursor);
                stages.add(upgradeStage(stage, frontier));
                groupKeys.add(stage.stageKey());
            }
            frontier = List.copyOf(groupKeys);
            index = end;
        }
        return new PipelineDraft(
                source.name(), source.description(), source.enabled(), stages, PipelineDefinitionOptions.v2Defaults());
    }

    /**
     * The exclusive end of the parallel group that starts at {@code index}: one past its last member, or just
     * past the stage itself when it names no group.
     */
    private static int parallelGroupEnd(List<PipelineStageDefinition> ordered, int index) {
        String group = ordered.get(index).parallelGroup();
        if (group == null || group.isBlank()) {
            return index + 1;
        }
        int end = index + 1;
        while (end < ordered.size()
                && ordered.get(end).runIf() == PipelineRunIf.ON_SUCCESS
                && group.equals(ordered.get(end).parallelGroup())) {
            end++;
        }
        return end;
    }

    private static PipelineDraft.Stage upgradeStage(PipelineStageDefinition stage, List<String> dependencies) {
        List<PipelineDependency> edges = dependencies.stream()
                .map(key -> new PipelineDependency(key, "SUCCESS"))
                .toList();
        PipelineFailurePolicy failurePolicy = stage.failurePolicy() == PipelineFailurePolicy.STOP
                ? PipelineFailurePolicy.STOP_PIPELINE
                : stage.failurePolicy();
        int configVersion = stage.configVersion();
        PipelineStageConfig config = stage.config();
        String configJson = stage.configJson();
        if (stage.kind() == PipelineStageKind.RELEASE && stage.configVersion() == 1) {
            PipelineStageConfigUpgrader.Upgraded upgraded =
                    PipelineStageConfigUpgrader.upgrade(stage.kind(), stage.configVersion(), stage.config());
            configVersion = upgraded.configVersion();
            config = upgraded.config();
            configJson = upgraded.configJson();
        }
        return new PipelineDraft.Stage(
                stage.stageKey(),
                stage.kind(),
                stage.positionIndex(),
                configVersion,
                config,
                configJson,
                failurePolicy,
                stage.runIf(),
                stage.timeoutSeconds(),
                stage.enabled(),
                null,
                edges,
                edges.size() > 1
                        ? new PipelineStageOrchestration(
                                null, PipelineJoin.all(), null, null, null, null, List.of(), null, null)
                        : PipelineStageOrchestration.empty());
    }
}
