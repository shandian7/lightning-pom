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

import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.core.pipeline.PipelineSubPipeline;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PipelineSubPipelineResolverTest {

    private static final Instant NOW = Instant.parse("2026-11-28T10:00:00Z");
    private static final Duration TIMEOUT = Duration.ofMillis(100);

    @Test
    void mapsOnlyExplicitParametersOutputsAndArtifacts() {
        PipelineDefinitionOptions parentOptions = options(
                List.of(new PipelineParameter("env", PipelineParameter.Type.STRING, true, null, List.of(), "", false)));
        PipelineDefinitionSnapshot parent = snapshot(parentOptions);
        PipelineDefinitionSnapshot child = snapshot(options(List.of(
                new PipelineParameter("env", PipelineParameter.Type.STRING, true, null, List.of(), "", false))));
        UUID artifact = UUID.randomUUID();
        PipelineSubPipeline call = new PipelineSubPipeline(
                UUID.randomUUID().toString(),
                1L,
                PipelineSubPipeline.Mode.SYNC,
                Map.of("env", "params.env"),
                Map.of("digest", "outputs.digest"),
                Map.of("bundle", "artifacts.build"),
                true);

        assertEquals(
                Map.of("env", "prod"),
                PipelineSubPipelineResolver.parameters(
                        call,
                        parent,
                        Map.of("env", "prod"),
                        List.of(),
                        Map.of(),
                        Set.of(),
                        UUID.randomUUID(),
                        0,
                        PipelineTriggerSource.MANUAL,
                        "owner",
                        NOW,
                        ZoneOffset.UTC,
                        TIMEOUT));
        assertEquals(
                Map.of("digest", "abc"),
                PipelineSubPipelineResolver.outputs(
                        call,
                        child,
                        Map.of("env", "prod"),
                        Map.of("digest", "abc"),
                        Map.of("build", List.of(artifact.toString())),
                        UUID.randomUUID(),
                        NOW,
                        ZoneOffset.UTC,
                        TIMEOUT));
        assertEquals(
                Map.of("bundle", List.of(artifact)),
                PipelineSubPipelineResolver.artifacts(call, Map.of("build", List.of(artifact.toString())), TIMEOUT));
    }

    @Test
    void secretReferencesCanBeMappedButNullOutputsAreRefused() {
        UUID secret = UUID.randomUUID();
        PipelineDefinitionOptions options = options(List.of(
                new PipelineParameter("token", PipelineParameter.Type.SECRET, true, null, List.of(), "", true)));
        PipelineSubPipeline call = new PipelineSubPipeline(
                UUID.randomUUID().toString(),
                1L,
                PipelineSubPipeline.Mode.SYNC,
                Map.of("token", "params.token"),
                Map.of("digest", "outputs.missing"),
                Map.of(),
                true);
        assertEquals(
                Map.of("token", secret.toString()),
                PipelineSubPipelineResolver.parameters(
                        call,
                        snapshot(options),
                        Map.of("token", secret.toString()),
                        List.of(),
                        Map.of(),
                        Set.of(),
                        UUID.randomUUID(),
                        0,
                        PipelineTriggerSource.MANUAL,
                        "owner",
                        NOW,
                        ZoneOffset.UTC,
                        TIMEOUT));
        assertThrows(
                PipelineConditionInvalidException.class,
                () -> PipelineSubPipelineResolver.outputs(
                        call,
                        snapshot(options),
                        Map.of(),
                        Map.of(),
                        Map.of(),
                        UUID.randomUUID(),
                        NOW,
                        ZoneOffset.UTC,
                        TIMEOUT));
    }

    private static PipelineDefinitionSnapshot snapshot(PipelineDefinitionOptions options) {
        return new PipelineDefinitionSnapshot(
                "mapping", "", true, 1, List.of(), false, options, PipelineExecutionMode.EXECUTE);
    }

    private static PipelineDefinitionOptions options(List<PipelineParameter> parameters) {
        return new PipelineDefinitionOptions(2, 8, 100, PipelineFailurePolicy.STOP_PIPELINE, 86400, parameters, null);
    }
}
