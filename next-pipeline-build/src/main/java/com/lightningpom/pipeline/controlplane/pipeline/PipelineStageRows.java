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
import com.lightningpom.pipeline.core.pipeline.PipelineJson;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageExecution;
import com.lightningpom.pipeline.core.pipeline.PipelineStageRun;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineStageStatus;
import com.lightningpom.pipeline.core.pipeline.PipelineTargetKind;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Builds and reads the stage rows a run is made of: the graph walk behind dependency checks, the definition
 * lookup for one row, and the {@code QUEUED} row a freshly created stage starts from.
 *
 * <p>Extracted from {@link PipelineExecutor} so the row shape - thirty-odd constructor arguments included - lives
 * next to the snapshot it comes from rather than between the driver loop and its converge logic.
 */
final class PipelineStageRows {

    private final Clock clock;

    PipelineStageRows(Clock clock) {
        this.clock = clock;
    }

    /** Every stage key the given stage transitively depends on, walking the definition snapshot's DAG. */
    Set<String> ancestorKeys(PipelineDefinitionSnapshot snapshot, String stageKey) {
        Map<String, PipelineStageSnapshot> byKey = new HashMap<>();
        snapshot.stages().forEach(stage -> byKey.put(stage.stageKey(), stage));
        Set<String> ancestors = new HashSet<>();
        ArrayDeque<String> pending = new ArrayDeque<>();
        PipelineStageSnapshot stage = byKey.get(stageKey);
        if (stage != null) {
            stage.dependsOn().forEach(dependency -> pending.add(dependency.stageKey()));
        }
        while (!pending.isEmpty()) {
            String key = pending.remove();
            if (!ancestors.add(key)) {
                continue;
            }
            PipelineStageSnapshot upstream = byKey.get(key);
            if (upstream != null) {
                upstream.dependsOn().forEach(dependency -> pending.add(dependency.stageKey()));
            }
        }
        return ancestors;
    }

    /** The configured definition matching a persisted stage row, or null when the snapshot no longer has it. */
    PipelineStageSnapshot definition(PipelineRun run, PipelineStageRun stage) {
        return PipelinePayloads.definitionSnapshot(run).stages().stream()
                .filter(definition -> definition.stageKey().equals(stage.stageKey()))
                .findFirst()
                .orElse(null);
    }

    PipelineStageRun stage(
            PipelineRun run,
            PipelineStageSnapshot definition,
            String resolvedJson,
            PipelineTargetKind targetKind,
            UUID targetId) {
        return stage(run, definition, resolvedJson, targetKind, targetId, "");
    }

    /** The {@code QUEUED} attempt row a freshly resolved stage starts from. */
    PipelineStageRun attempt(
            PipelineRun run,
            PipelineStageSnapshot definition,
            String targetKey,
            Resolved resolved,
            int attempt,
            Instant now,
            PipelineStageExecution execution) {
        return new PipelineStageRun(
                UUID.randomUUID(),
                run.tenantId(),
                run.id(),
                null,
                definition.stageKey(),
                attempt,
                targetKey,
                resolved.targetKind(),
                resolved.targetId(),
                PipelineStageStatus.QUEUED,
                definition.configVersion(),
                PipelineJson.writeConfig(definition.config()),
                resolved.json(),
                resolved.upstreamStageRunId(),
                resolved.buildRunId(),
                null,
                null,
                null,
                null,
                null,
                1,
                0,
                0,
                false,
                0,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                now,
                now,
                execution);
    }

    PipelineStageRun stage(
            PipelineRun run,
            PipelineStageSnapshot definition,
            String resolvedJson,
            PipelineTargetKind targetKind,
            UUID targetId,
            String targetKey) {
        Instant now = clock.instant();
        return new PipelineStageRun(
                UUID.randomUUID(),
                run.tenantId(),
                run.id(),
                null,
                definition.stageKey(),
                1,
                targetKey,
                targetKind,
                targetId,
                PipelineStageStatus.QUEUED,
                definition.configVersion(),
                PipelineJson.writeConfig(definition.config()),
                resolvedJson,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                1,
                0,
                0,
                false,
                0,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                now,
                now);
    }
}
