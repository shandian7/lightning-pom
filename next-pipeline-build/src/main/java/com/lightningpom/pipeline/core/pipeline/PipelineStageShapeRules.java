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

import static com.lightningpom.pipeline.core.pipeline.PipelineValidator.MAX_STAGES;

import com.lightningpom.core.pipeline.PipelineStageKind;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/** Stage snapshot shape, uniqueness, runIf policy and parallel-group rules for {@link PipelineStageRules}. */
final class PipelineStageShapeRules {

    private PipelineStageShapeRules() {}

    static List<PipelineStageSnapshot> orderedNonEmpty(List<PipelineStageSnapshot> stages) {
        if (stages == null || stages.isEmpty() || stages.stream().noneMatch(PipelineStageSnapshot::enabled)) {
            throw new StageRefInvalidException("a pipeline needs at least one enabled stage");
        }
        if (stages.size() > MAX_STAGES) {
            throw new StageRefInvalidException("a pipeline has at most " + MAX_STAGES + " stages");
        }
        return stages.stream()
                .sorted(Comparator.comparingInt(PipelineStageSnapshot::positionIndex))
                .toList();
    }

    static void checkShape(PipelineStageSnapshot stage, boolean first, Set<String> keys, Set<Integer> positions) {
        requireStageKey(stage, keys, positions);
        requireKindAndVersion(stage);
        requireRunIfPolicy(stage, first);
    }

    private static void requireStageKey(PipelineStageSnapshot stage, Set<String> keys, Set<Integer> positions) {
        if (stage.stageKey() == null || !stage.stageKey().matches("[a-z][a-z0-9_-]{0,63}")) {
            throw new StageRefInvalidException("stageKey must match [a-z][a-z0-9_-]{0,63}");
        }
        if (!keys.add(stage.stageKey()) || !positions.add(stage.positionIndex())) {
            throw new StageRefInvalidException("stageKey and positionIndex must be unique");
        }
    }

    private static void requireKindAndVersion(PipelineStageSnapshot stage) {
        if (stage.kind() == null) {
            throw new StageRefInvalidException("stage kind is required");
        }
        if (stage.configVersion() != 1 && !(stage.configVersion() == 2 && stage.kind() == PipelineStageKind.RELEASE)) {
            throw new StageRefInvalidException("configVersion 2 is supported only for RELEASE");
        }
    }

    private static void requireRunIfPolicy(PipelineStageSnapshot stage, boolean first) {
        if (stage.failurePolicy() == null || stage.runIf() == null) {
            throw new StageRefInvalidException("failurePolicy and runIf are required");
        }
        if (first && stage.runIf() != PipelineRunIf.ON_SUCCESS) {
            throw new StageRefInvalidException("the first stage must use ON_SUCCESS");
        }
        if (!finalizerAllowed(stage)) {
            throw new StageRefInvalidException("only SCRIPT and NOTIFY may be finalizers");
        }
    }

    private static boolean finalizerAllowed(PipelineStageSnapshot stage) {
        return stage.runIf() == PipelineRunIf.ON_SUCCESS
                || stage.kind() == PipelineStageKind.SCRIPT
                || stage.kind() == PipelineStageKind.NOTIFY;
    }

    static void validateParallelGroups(List<PipelineStageSnapshot> ordered) {
        for (int start = 0; start < ordered.size(); ) {
            String group = ordered.get(start).parallelGroup();
            if (group == null || group.isBlank()) {
                start++;
                continue;
            }
            int end = runEnd(ordered, start, group);
            validateParallelGroup(ordered, group, start, end);
            start = end;
        }
    }

    private static int runEnd(List<PipelineStageSnapshot> ordered, int start, String group) {
        int end = start + 1;
        while (end < ordered.size() && group.equals(ordered.get(end).parallelGroup())) {
            end++;
        }
        return end;
    }

    private static void validateParallelGroup(List<PipelineStageSnapshot> ordered, String group, int start, int end) {
        if (!group.matches("[a-z][a-z0-9_-]{0,63}")) {
            throw new StageRefInvalidException("parallelGroup must match [a-z][a-z0-9_-]{0,63}");
        }
        if (end - start < 2 || end - start > 4) {
            throw new StageRefInvalidException("a parallel group needs 2 to 4 adjacent stages");
        }
        for (int index = start; index < end; index++) {
            requireParallelMemberAllowed(ordered.get(index));
        }
    }

    private static void requireParallelMemberAllowed(PipelineStageSnapshot stage) {
        if (stage.kind() == PipelineStageKind.APPROVAL || stage.runIf() != PipelineRunIf.ON_SUCCESS) {
            throw new StageRefInvalidException("APPROVAL and finalizers cannot run in a parallel group");
        }
    }
}
