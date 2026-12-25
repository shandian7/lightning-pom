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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.alert.AlertChannel;
import com.lightningpom.core.alert.AlertChannelKind;
import com.lightningpom.core.alert.AlertChannelProvider;
import com.lightningpom.core.alert.AlertChannelStore;
import com.lightningpom.core.asset.SealedSecret;
import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineFeatures;
import com.lightningpom.core.pipeline.PipelineJoin;
import com.lightningpom.core.pipeline.PipelineNotFoundException;
import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.support.NoTransactionUnitOfWork;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineGraphValidator;
import com.lightningpom.pipeline.core.pipeline.PipelineRunIf;
import com.lightningpom.pipeline.core.pipeline.PipelineSimulation;
import com.lightningpom.pipeline.core.pipeline.PipelineSimulationRequest;
import com.lightningpom.pipeline.core.pipeline.PipelineSimulationResult;
import com.lightningpom.pipeline.core.pipeline.PipelineSimulationStore;
import com.lightningpom.pipeline.core.pipeline.PipelineStageConfig;
import com.lightningpom.pipeline.core.pipeline.PipelineStageDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineStageOrchestration;
import com.lightningpom.pipeline.core.pipeline.PipelineStore;
import com.lightningpom.pipeline.core.pipeline.PipelineValidator;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SimulatePipelineUseCaseTest {

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final Principal OWNER = new Principal("owner", TENANT, Set.of(Role.OWNER));
    private static final Principal OBSERVER = new Principal("observer", TENANT, Set.of(Role.OBSERVER));
    private static final Instant NOW = Instant.parse("2026-11-28T10:00:00Z");

    @Test
    void predictsAndStoresAV2GraphWithoutCreatingARun() {
        PipelineDefinition definition = definition(2);
        RecordingSimulations simulations = new RecordingSimulations();
        RecordingAudit audit = new RecordingAudit();
        SimulatePipelineUseCase useCase = useCase(definition, simulations, audit);

        PipelineSimulationResult result = useCase.simulate(
                OWNER,
                TENANT,
                definition.id(),
                new PipelineSimulationRequest(Map.of("env", "prod"), Map.of("notify", "FAILED"), Map.of(), true),
                NOW);

        assertEquals(definition.id(), result.definitionId());
        assertEquals(List.of("notify"), result.topologicalOrder());
        assertEquals(List.of(List.of("notify")), result.readyWaves());
        assertTrue(result.warnings().contains("SIMULATED_FAILURE: notify"));
        assertEquals(1, simulations.rows.size());
        assertEquals(NOW.plus(Duration.ofHours(24)), simulations.rows.getFirst().expiresAt());
        assertEquals(1, audit.events.size());
    }

    @Test
    void supportsV1AndRefusesUnauthorizedOrMissingDefinitions() {
        PipelineDefinition definition = definition(1);
        SimulatePipelineUseCase useCase = useCase(definition, new RecordingSimulations(), new RecordingAudit());
        assertTrue(
                useCase.simulate(OWNER, TENANT, definition.id(), new PipelineSimulationRequest(Map.of(), Map.of()), NOW)
                        .errors()
                        .isEmpty());
        assertThrows(
                AuthorizationException.class,
                () -> useCase.simulate(
                        OBSERVER, TENANT, definition.id(), new PipelineSimulationRequest(Map.of(), Map.of()), NOW));
        assertThrows(
                PipelineNotFoundException.class,
                () -> useCase.simulate(
                        OWNER, TENANT, UUID.randomUUID(), new PipelineSimulationRequest(Map.of(), Map.of()), NOW));
        assertThrows(
                com.lightningpom.pipeline.core.pipeline.PipelineConditionInvalidException.class,
                () -> useCase.simulate(
                        OWNER,
                        TENANT,
                        definition.id(),
                        new PipelineSimulationRequest(Map.of("unknown", "x"), Map.of(), Map.of(), false),
                        NOW));
    }

    private static SimulatePipelineUseCase useCase(
            PipelineDefinition definition, RecordingSimulations simulations, RecordingAudit audit) {
        PipelineStore store = store(definition);
        UUID channelId = UUID.randomUUID();
        AlertChannel channel = new AlertChannel(
                channelId,
                TENANT,
                "channel",
                AlertChannelKind.WEBHOOK,
                AlertChannelProvider.GENERIC,
                "https://example.invalid",
                new SealedSecret("sealed", 1),
                true,
                "owner",
                NOW,
                "owner",
                NOW);
        AlertChannelStore channels = (AlertChannelStore) Proxy.newProxyInstance(
                AlertChannelStore.class.getClassLoader(),
                new Class<?>[] {AlertChannelStore.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("find")) {
                        return Optional.of(channel);
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
        PipelineValidator validator = new PipelineValidator(null, null, null, channels, null, null);
        PipelineFeatures features =
                new PipelineFeatures(true, true, true, true, true, true, true, false, false, false, false);
        return new SimulatePipelineUseCase(
                store,
                new PipelineGraphValidator(validator, store, features),
                validator,
                simulations,
                features,
                audit,
                NoTransactionUnitOfWork.INSTANCE);
    }

    private static PipelineStore store(PipelineDefinition definition) {
        return (PipelineStore) Proxy.newProxyInstance(
                PipelineStore.class.getClassLoader(), new Class<?>[] {PipelineStore.class}, (proxy, method, args) -> {
                    if (method.getName().equals("findDefinition")) {
                        return Optional.of(definition).filter(row -> row.id().equals(args[1]));
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    private static PipelineDefinition definition(int formatVersion) {
        UUID id = UUID.randomUUID();
        PipelineStageConfig config = PipelineStageConfig.notify(UUID.randomUUID(), "PIPELINE_RUN_RESULT", Map.of());
        PipelineStageDefinition stage = new PipelineStageDefinition(
                UUID.randomUUID(),
                TENANT.value(),
                id,
                "notify",
                PipelineStageKind.NOTIFY,
                0,
                1,
                config,
                com.lightningpom.pipeline.core.pipeline.PipelineJson.writeConfig(config),
                formatVersion == 2 ? PipelineFailurePolicy.STOP_PIPELINE : PipelineFailurePolicy.STOP,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                NOW,
                NOW,
                List.of(),
                new PipelineStageOrchestration(
                        null, PipelineJoin.all(), null, null, null, null, List.of(), null, null));
        return new PipelineDefinition(
                id,
                TENANT.value(),
                "simulate",
                "",
                true,
                1,
                1,
                "owner",
                NOW,
                "owner",
                NOW,
                null,
                List.of(stage),
                new PipelineDefinitionOptions(
                        formatVersion,
                        8,
                        100,
                        formatVersion == 2 ? PipelineFailurePolicy.STOP_PIPELINE : PipelineFailurePolicy.STOP,
                        86400,
                        List.of(new PipelineParameter(
                                "env", PipelineParameter.Type.STRING, false, "prod", List.of(), "", false)),
                        null));
    }

    private static final class RecordingSimulations implements PipelineSimulationStore {
        private final List<PipelineSimulation> rows = new ArrayList<>();

        @Override
        public void save(PipelineSimulation simulation) {
            rows.add(simulation);
        }

        @Override
        public int deleteExpired(Instant now) {
            return (int)
                    rows.stream().filter(row -> !row.expiresAt().isAfter(now)).count();
        }
    }
}
