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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineDependency;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineFormatUnsupportedException;
import com.lightningpom.core.pipeline.PipelineReleaseTargetConfig;
import com.lightningpom.core.pipeline.PipelineStageKind;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PipelineFormatUpgraderTest {

    private static final Instant NOW = Instant.parse("2026-11-27T10:00:00Z");

    @Test
    void linearStagesBecomeExplicitDependenciesAndFinalizersStayGlobal() {
        PipelineDefinition source = definition(
                stage("build", 0, PipelineRunIf.ON_SUCCESS, null),
                stage("test", 1, PipelineRunIf.ON_SUCCESS, null),
                stage("notify", 2, PipelineRunIf.ALWAYS, null));

        PipelineDraft draft = PipelineFormatUpgrader.upgrade(source);

        assertEquals(2, draft.options().formatVersion());
        assertTrue(draft.stages().getFirst().dependsOn().isEmpty());
        assertEquals(
                List.of("build"),
                draft.stages().get(1).dependsOn().stream()
                        .map(PipelineDependency::stageKey)
                        .toList());
        assertTrue(draft.stages().get(2).dependsOn().isEmpty());
        assertEquals(
                PipelineFailurePolicy.STOP_PIPELINE, draft.stages().getFirst().failurePolicy());
    }

    @Test
    void parallelGroupsBecomeABarrierOverTheWholeGroup() {
        PipelineDefinition source = definition(
                stage("build", 0, PipelineRunIf.ON_SUCCESS, null),
                stage("test-a", 1, PipelineRunIf.ON_SUCCESS, "checks"),
                stage("test-b", 2, PipelineRunIf.ON_SUCCESS, "checks"),
                stage("release", 3, PipelineRunIf.ON_SUCCESS, null));

        PipelineDraft draft = PipelineFormatUpgrader.upgrade(source);

        assertEquals(List.of("build"), dependencyKeys(draft.stages().get(1)));
        assertEquals(List.of("build"), dependencyKeys(draft.stages().get(2)));
        assertEquals(List.of("test-a", "test-b"), dependencyKeys(draft.stages().get(3)));
    }

    @Test
    void releaseV1ConfigBecomesAnExplicitV2TargetSet() {
        PipelineDefinition source =
                definition(stage("build", 0, PipelineRunIf.ON_SUCCESS, null), releaseStage("release", 1));

        PipelineDraft draft = PipelineFormatUpgrader.upgrade(source);

        PipelineDraft.Stage release = draft.stages().get(1);
        assertEquals(2, release.configVersion());
        assertEquals(List.of("build"), release.config().upstreamStageKeys());
        assertEquals("build", release.config().targets().getFirst().upstreamStageKey());
        assertTrue(release.configJson().contains("\"upstreamStageKeys\""));
    }

    @Test
    void refusesNonTrailingFinalizersAndAlreadyV2Definitions() {
        PipelineDefinition invalid = definition(
                stage("notify", 0, PipelineRunIf.ALWAYS, null), stage("build", 1, PipelineRunIf.ON_SUCCESS, null));
        assertThrows(PipelineGraphInvalidException.class, () -> PipelineFormatUpgrader.upgrade(invalid));

        PipelineDefinition v2 = new PipelineDefinition(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "v2",
                "",
                true,
                1,
                1,
                "owner",
                NOW,
                "owner",
                NOW,
                null,
                List.of(stage("build", 0, PipelineRunIf.ON_SUCCESS, null)),
                PipelineDefinitionOptions.v2Defaults());
        assertThrows(PipelineFormatUnsupportedException.class, () -> PipelineFormatUpgrader.upgrade(v2));
    }

    private static List<String> dependencyKeys(PipelineDraft.Stage stage) {
        return stage.dependsOn().stream().map(PipelineDependency::stageKey).toList();
    }

    private static PipelineDefinition definition(PipelineStageDefinition... stages) {
        return new PipelineDefinition(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "pipeline",
                "",
                true,
                1,
                1,
                "owner",
                NOW,
                "owner",
                NOW,
                null,
                List.of(stages));
    }

    private static PipelineStageDefinition releaseStage(String key, int position) {
        PipelineStageConfig config = PipelineStageConfig.release(
                "build",
                List.of(new PipelineReleaseTargetConfig(UUID.randomUUID(), "root", "app/current", true, null)),
                null,
                null);
        return new PipelineStageDefinition(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                key,
                PipelineStageKind.RELEASE,
                position,
                1,
                config,
                PipelineJson.writeConfig(config),
                PipelineFailurePolicy.STOP,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                NOW,
                NOW);
    }

    private static PipelineStageDefinition stage(String key, int position, PipelineRunIf runIf, String parallelGroup) {
        PipelineStageConfig config = PipelineStageConfig.build(UUID.randomUUID());
        return new PipelineStageDefinition(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                key,
                runIf == PipelineRunIf.ON_SUCCESS ? PipelineStageKind.BUILD : PipelineStageKind.NOTIFY,
                position,
                1,
                config,
                PipelineJson.writeConfig(config),
                PipelineFailurePolicy.STOP,
                runIf,
                60,
                true,
                parallelGroup,
                NOW,
                NOW);
    }
}
