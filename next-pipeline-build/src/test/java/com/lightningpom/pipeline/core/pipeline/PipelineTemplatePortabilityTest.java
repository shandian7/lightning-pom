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

import static com.lightningpom.pipeline.core.pipeline.PipelineTemplatePortability.Binding;
import static com.lightningpom.pipeline.core.pipeline.PipelineTemplatePortability.ResourceType;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineReleaseTargetConfig;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineTemplateBindingInvalidException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** §17.7.5: the portable view is placeholders only, and binding it back restores the exact stage graph. */
class PipelineTemplatePortabilityTest {

    private static final UUID BUILD = UUID.randomUUID();
    private static final UUID SCRIPT = UUID.randomUUID();
    private static final UUID AGENT = UUID.randomUUID();
    private static final UUID TARGET_AGENT = UUID.randomUUID();
    private static final UUID PRE_SCRIPT = UUID.randomUUID();
    private static final UUID POST_SCRIPT = UUID.randomUUID();
    private static final UUID CHANNEL = UUID.randomUUID();
    private static final UUID SECRET = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-11-29T10:00:00Z");

    private static PipelineTemplate template() {
        PipelineStageSnapshot build = stage("build", PipelineStageKind.BUILD, PipelineStageConfig.build(BUILD));
        PipelineStageSnapshot script = stage(
                "script",
                PipelineStageKind.SCRIPT,
                PipelineStageConfig.script(
                        SCRIPT, AGENT, Map.of("env", "prod"), Map.of("TOKEN", SECRET.toString()), Map.of()));
        PipelineStageSnapshot release = stage(
                "release",
                PipelineStageKind.RELEASE,
                PipelineStageConfig.release(
                        "build",
                        List.of(new PipelineReleaseTargetConfig(TARGET_AGENT, "root-1", "app", true, null)),
                        PRE_SCRIPT,
                        POST_SCRIPT));
        PipelineStageSnapshot notify = stage(
                "notify",
                PipelineStageKind.NOTIFY,
                PipelineStageConfig.notify(CHANNEL, "PIPELINE_RUN_RESULT", Map.of()));
        return new PipelineTemplate(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "release-train",
                "three repositories to twenty machines",
                3,
                List.of(build, script, release, notify),
                "owner",
                "owner",
                NOW,
                NOW,
                null,
                new PipelineDefinitionOptions(2, 8, 100, PipelineFailurePolicy.STOP_PIPELINE, 86400, List.of(), null));
    }

    private static PipelineStageSnapshot stage(String key, PipelineStageKind kind, PipelineStageConfig config) {
        return new PipelineStageSnapshot(
                key,
                kind,
                0,
                1,
                config,
                PipelineFailurePolicy.STOP_PIPELINE,
                PipelineRunIf.ON_SUCCESS,
                60,
                true,
                null,
                List.of(),
                PipelineStageOrchestration.empty());
    }

    @Test
    void thePortableViewCarriesPlaceholdersAndNoConcreteResourceIds() {
        PipelineTemplate template = template();
        PipelineTemplatePortable portable = PipelineTemplatePortability.portable(template);
        String rendered = portable.toString();
        for (UUID id : List.of(BUILD, SCRIPT, AGENT, TARGET_AGENT, PRE_SCRIPT, POST_SCRIPT, CHANNEL, SECRET)) {
            assertFalse(rendered.contains(id.toString()), "portable view leaked " + id);
        }
        assertTrue(rendered.contains(PipelineTemplatePortability.resource("build", "buildConfigId")));
        assertTrue(rendered.contains(PipelineTemplatePortability.resource("script", "scriptId")));
        assertTrue(rendered.contains(PipelineTemplatePortability.resource("release", "targets.0.agentId")));
        assertTrue(rendered.contains(PipelineTemplatePortability.secret("script", "TOKEN")));
        assertEquals("release-train", portable.name());
        assertEquals(2, portable.formatVersion());
    }

    @Test
    void slotsAreExactlyTheBindingsTheRecipientMustSupply() {
        Set<String> slots = PipelineTemplatePortability.placeholders(template().stages());
        assertEquals(
                Set.of(
                        PipelineTemplatePortability.resource("build", "buildConfigId"),
                        PipelineTemplatePortability.resource("script", "scriptId"),
                        PipelineTemplatePortability.resource("script", "agentId"),
                        PipelineTemplatePortability.secret("script", "TOKEN"),
                        PipelineTemplatePortability.resource("release", "targets.0.agentId"),
                        PipelineTemplatePortability.resource("release", "preScriptId"),
                        PipelineTemplatePortability.resource("release", "postScriptId"),
                        PipelineTemplatePortability.resource("notify", "channelId")),
                slots);
    }

    @Test
    void bindingThePlaceholdersRestoresTheOriginalConfigs() {
        PipelineTemplate template = template();
        List<PipelineStageSnapshot> bound = PipelineTemplatePortability.bind(
                template.stages(),
                List.of(
                        new Binding(
                                PipelineTemplatePortability.resource("build", "buildConfigId"),
                                ResourceType.BUILD_CONFIG,
                                BUILD),
                        new Binding(
                                PipelineTemplatePortability.resource("script", "scriptId"),
                                ResourceType.SCRIPT,
                                SCRIPT),
                        new Binding(
                                PipelineTemplatePortability.resource("script", "agentId"), ResourceType.AGENT, AGENT),
                        new Binding(PipelineTemplatePortability.secret("script", "TOKEN"), ResourceType.SECRET, SECRET),
                        new Binding(
                                PipelineTemplatePortability.resource("release", "targets.0.agentId"),
                                ResourceType.AGENT,
                                TARGET_AGENT),
                        new Binding(
                                PipelineTemplatePortability.resource("release", "preScriptId"),
                                ResourceType.SCRIPT,
                                PRE_SCRIPT),
                        new Binding(
                                PipelineTemplatePortability.resource("release", "postScriptId"),
                                ResourceType.SCRIPT,
                                POST_SCRIPT),
                        new Binding(
                                PipelineTemplatePortability.resource("notify", "channelId"),
                                ResourceType.CHANNEL,
                                CHANNEL)));
        assertEquals(
                template.stages().stream().map(PipelineStageSnapshot::config).toList(),
                bound.stream().map(PipelineStageSnapshot::config).toList());
        assertEquals(
                template.stages().stream().map(PipelineStageSnapshot::stageKey).collect(Collectors.toList()),
                bound.stream().map(PipelineStageSnapshot::stageKey).collect(Collectors.toList()));
    }

    @Test
    void approvalAndSubPipelineStagesCannotCrossATenantBoundary() {
        PipelineStageSnapshot approval = stage(
                "approve",
                PipelineStageKind.APPROVAL,
                PipelineStageConfig.approval(List.of(UUID.randomUUID()), 600, "FAIL"));
        assertThrows(
                PipelineTemplateBindingInvalidException.class,
                () -> PipelineTemplatePortability.requirePortable(List.of(approval)));
        PipelineStageSnapshot pipeline = stage("child", PipelineStageKind.PIPELINE, PipelineStageConfig.empty());
        assertThrows(
                PipelineTemplateBindingInvalidException.class,
                () -> PipelineTemplatePortability.requirePortable(List.of(pipeline)));
    }

    @Test
    void aMissingBindingFailsClosed() {
        PipelineTemplate template = template();
        assertThrows(
                PipelineTemplateBindingInvalidException.class,
                () -> PipelineTemplatePortability.bind(
                        template.stages(),
                        List.of(new Binding(
                                PipelineTemplatePortability.resource("build", "buildConfigId"),
                                ResourceType.BUILD_CONFIG,
                                BUILD))));
    }
}
