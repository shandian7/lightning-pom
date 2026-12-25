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

import com.lightningpom.core.pipeline.PipelineConcurrency;
import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineParameter;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PipelineParameterResolverTest {

    private static final UUID DEFINITION = UUID.randomUUID();
    private static final UUID SECRET = UUID.randomUUID();

    @Test
    void resolvesDefaultsTypesSecretReferencesAndConcurrencyKey() {
        PipelineDefinitionOptions options = new PipelineDefinitionOptions(
                2,
                8,
                100,
                PipelineFailurePolicy.STOP_PIPELINE,
                86400,
                List.of(
                        new PipelineParameter(
                                "env",
                                PipelineParameter.Type.STRING,
                                true,
                                null,
                                List.of("staging", "prod"),
                                "",
                                false),
                        new PipelineParameter("count", PipelineParameter.Type.NUMBER, false, 2, List.of(), "", false),
                        new PipelineParameter(
                                "token", PipelineParameter.Type.SECRET, true, null, List.of(), "", false)),
                new PipelineConcurrency("deploy-${params.env}", 1, null, PipelineConcurrency.OnLimit.QUEUE, 3600, 5));

        PipelineParameterResolver.Resolved resolved = PipelineParameterResolver.resolve(
                options, DEFINITION, Map.of("env", "prod", "token", SECRET.toString()));

        assertEquals("deploy-prod", resolved.concurrencyKey());
        assertEquals(2, resolved.values().get("count"));
        assertEquals(SECRET.toString(), resolved.values().get("token"));
        assertEquals("{\"count\":2,\"env\":\"prod\",\"token\":\"" + SECRET + "\"}", resolved.json());
    }

    @Test
    void rejectsMissingUnknownWrongTypeEnumAndPlaintextSecrets() {
        PipelineDefinitionOptions options = new PipelineDefinitionOptions(
                2,
                8,
                100,
                PipelineFailurePolicy.STOP_PIPELINE,
                86400,
                List.of(
                        new PipelineParameter(
                                "env", PipelineParameter.Type.STRING, true, null, List.of("prod"), "", false),
                        new PipelineParameter(
                                "token", PipelineParameter.Type.SECRET, false, null, List.of(), "", false)),
                null);

        assertThrows(
                PipelineConditionInvalidException.class,
                () -> PipelineParameterResolver.resolve(options, DEFINITION, Map.of()));
        assertThrows(
                PipelineConditionInvalidException.class,
                () -> PipelineParameterResolver.resolve(options, DEFINITION, Map.of("env", "prod", "extra", 1)));
        assertThrows(
                PipelineConditionInvalidException.class,
                () -> PipelineParameterResolver.resolve(options, DEFINITION, Map.of("env", 1)));
        assertThrows(
                PipelineConditionInvalidException.class,
                () -> PipelineParameterResolver.resolve(options, DEFINITION, Map.of("env", "staging")));
        assertThrows(
                PipelineConditionInvalidException.class,
                () -> PipelineParameterResolver.resolve(options, DEFINITION, Map.of("env", "prod", "token", "plain")));
    }

    @Test
    void usesDefinitionScopedDefaultConcurrencyKey() {
        PipelineDefinitionOptions options = PipelineDefinitionOptions.v2Defaults();
        assertEquals(
                "definition:" + DEFINITION,
                PipelineParameterResolver.resolve(options, DEFINITION, Map.of()).concurrencyKey());
    }
}
