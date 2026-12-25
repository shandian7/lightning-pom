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
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PipelineCompositionModelsTest {

    private static final Instant NOW = Instant.parse("2026-11-28T10:00:00Z");

    @Test
    void revisionsAndSubRunEventsEnforceTheirDurableInvariants() {
        UUID tenant = UUID.randomUUID();
        UUID definition = UUID.randomUUID();
        PipelineDefinitionRevision revision =
                new PipelineDefinitionRevision(tenant, definition, 1, "{}", null, "owner", NOW);
        assertEquals(1, revision.version());
        assertThrows(
                IllegalArgumentException.class,
                () -> new PipelineDefinitionRevision(tenant, definition, 0, "{}", null, "owner", NOW));
        assertThrows(
                IllegalArgumentException.class,
                () -> new PipelineDefinitionRevision(tenant, definition, 1, "{}", "x".repeat(401), "owner", NOW));

        PipelineSubRunEvent event = new PipelineSubRunEvent(
                tenant,
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                PipelineSubRunEvent.State.PENDING,
                null,
                null,
                null,
                null,
                NOW);
        assertEquals("{}", event.payloadJson());
        assertThrows(
                NullPointerException.class,
                () -> new PipelineSubRunEvent(
                        null,
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        PipelineSubRunEvent.State.PENDING,
                        "{}",
                        null,
                        null,
                        null,
                        NOW));
    }

    @Test
    void simulationAndSnapshotCarryTheirRetentionAndExecutionMode() {
        PipelineSimulation simulation = new PipelineSimulation(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "{}", "{}", NOW, NOW.plusSeconds(86400));
        assertEquals(NOW.plusSeconds(86400), simulation.expiresAt());
        assertThrows(
                NullPointerException.class,
                () -> new PipelineSimulation(
                        null, UUID.randomUUID(), UUID.randomUUID(), "{}", "{}", NOW, NOW.plusSeconds(86400)));
        PipelineDefinitionSnapshot snapshot = new PipelineDefinitionSnapshot(
                "dry",
                "",
                true,
                1,
                List.of(),
                false,
                PipelineDefinitionOptions.v1Defaults(),
                PipelineExecutionMode.DRY_RUN);
        assertEquals(PipelineExecutionMode.DRY_RUN, snapshot.executionMode());
        assertEquals(
                PipelineExecutionMode.EXECUTE, snapshot.withExecutionMode(null).executionMode());
    }

    @Test
    void artifactReferencesExposeExpiryAndRejectInvalidAttempts() {
        UUID id = UUID.randomUUID();
        PipelineArtifactIndex artifact = new PipelineArtifactIndex(
                id,
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                1,
                UUID.randomUUID(),
                "artifacts/1",
                "manifest.txt",
                "a".repeat(64),
                1,
                9,
                NOW,
                NOW);
        assertEquals(PipelineArtifactStatus.AVAILABLE, artifact.statusAt(NOW.minusSeconds(1)));
        assertEquals(PipelineArtifactStatus.EXPIRED, artifact.statusAt(NOW));
        assertThrows(
                IllegalArgumentException.class,
                () -> new PipelineArtifactIndex(
                        id,
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        1,
                        UUID.randomUUID(),
                        "artifacts/1",
                        "manifest.txt",
                        "a".repeat(64),
                        1,
                        9,
                        NOW,
                        NOW,
                        0));
        assertEquals(
                id,
                new PipelineStageUpstreamArtifact(
                                UUID.randomUUID(),
                                UUID.randomUUID(),
                                UUID.randomUUID(),
                                UUID.randomUUID(),
                                UUID.randomUUID(),
                                id,
                                NOW)
                        .artifactIndexId());
    }

    @Test
    void simulationResultKeepsWavesWarningsAndCountsTogether() {
        PipelineSimulationResult result = new PipelineSimulationResult(
                UUID.randomUUID(),
                UUID.randomUUID(),
                List.of("a"),
                List.of(List.of("a")),
                List.of("a"),
                Map.of("a", "TRUE"),
                Map.of("a", "ROOT"),
                1,
                2,
                3,
                List.of("warning"),
                List.of(),
                false,
                NOW,
                NOW.plusSeconds(86400));
        assertEquals(2, result.matrixInstances());
        assertEquals(3, result.loopInstances());
        assertEquals(List.of("warning"), result.warnings());
    }
}
