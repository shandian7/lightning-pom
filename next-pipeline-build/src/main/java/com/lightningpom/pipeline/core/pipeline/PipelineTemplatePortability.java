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
import com.lightningpom.core.pipeline.PipelineReleaseTargetConfig;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineTemplateBindingInvalidException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The placeholder boundary between a template and a foreign tenant.
 *
 * <p>A portable stage keeps every orchestration field that is about the graph itself (dependencies,
 * conditions, joins, retries, matrices, loops, outputs, concurrency keys) but replaces each concrete
 * resource id with a stable placeholder. {@link #slots(List)} enumerates exactly those placeholders,
 * {@link #portable(PipelineTemplate)} renders them, and {@link #bind(List, List)} reverses the
 * transformation once the recipient has supplied resources of its own.
 */
public final class PipelineTemplatePortability {

    public static final String RESOURCE_PREFIX = "{{resource:";
    public static final String SECRET_PREFIX = "{{secret:";
    public static final String SUFFIX = "}}";

    private PipelineTemplatePortability() {}

    /** The five resource kinds a recipient can bind, plus the secret value behind a secretRef. */
    public enum ResourceType {
        BUILD_CONFIG,
        SCRIPT,
        AGENT,
        CHANNEL,
        SECRET
    }

    public record Binding(String placeholder, ResourceType resourceType, UUID resourceId) {

        public Binding {
            if (placeholder == null || placeholder.isBlank()) {
                throw new PipelineTemplateBindingInvalidException("every resource binding needs a placeholder");
            }
            if (resourceType == null || resourceId == null) {
                throw new PipelineTemplateBindingInvalidException("binding " + placeholder + " needs a type and an id");
            }
        }
    }

    public record Slot(String placeholder, ResourceType resourceType) {}

    /**
     * Rejects the two stage kinds whose configuration names tenant-local people or definitions rather
     * than one of the five bindable resource kinds: approvers and sub-pipelines cannot cross a tenant.
     */
    public static void requirePortable(List<PipelineStageSnapshot> stages) {
        for (PipelineStageSnapshot stage : stages == null ? List.<PipelineStageSnapshot>of() : stages) {
            if (stage.kind() == PipelineStageKind.APPROVAL) {
                throw new PipelineTemplateBindingInvalidException(
                        "APPROVAL stages name this tenant's approvers and cannot be shared across tenants");
            }
            if (stage.kind() == PipelineStageKind.PIPELINE) {
                throw new PipelineTemplateBindingInvalidException(
                        "PIPELINE stages name this tenant's definitions and cannot be shared across tenants");
            }
            if (stage.orchestration().pipeline() != null
                    || stage.orchestration().approval() != null) {
                throw new PipelineTemplateBindingInvalidException("stage " + stage.stageKey()
                        + " carries a sub-pipeline or approval policy that cannot cross tenants");
            }
        }
    }

    public static List<Slot> slots(List<PipelineStageSnapshot> stages) {
        List<Slot> slots = new ArrayList<>();
        for (PipelineStageSnapshot stage : stages == null ? List.<PipelineStageSnapshot>of() : stages) {
            PipelineStageConfig config = stage.config();
            String key = stage.stageKey();
            switch (stage.kind()) {
                case BUILD ->
                    add(slots, config.buildConfigId(), ResourceType.BUILD_CONFIG, resource(key, "buildConfigId"));
                case SCRIPT -> {
                    add(slots, config.scriptId(), ResourceType.SCRIPT, resource(key, "scriptId"));
                    if (config.agentId() != null) {
                        add(slots, config.agentId(), ResourceType.AGENT, resource(key, "agentId"));
                    }
                    for (int index = 0; index < config.agentIds().size(); index++) {
                        add(
                                slots,
                                config.agentIds().get(index),
                                ResourceType.AGENT,
                                resource(key, "agentIds." + index));
                    }
                }
                case RELEASE -> {
                    for (int index = 0; index < config.targets().size(); index++) {
                        PipelineReleaseTargetConfig target = config.targets().get(index);
                        add(
                                slots,
                                target.agentId(),
                                ResourceType.AGENT,
                                resource(key, "targets." + index + ".agentId"));
                    }
                    add(slots, config.preScriptId(), ResourceType.SCRIPT, resource(key, "preScriptId"));
                    add(slots, config.postScriptId(), ResourceType.SCRIPT, resource(key, "postScriptId"));
                }
                case NOTIFY -> add(slots, config.channelId(), ResourceType.CHANNEL, resource(key, "channelId"));
                case APPROVAL, PIPELINE ->
                    throw new PipelineTemplateBindingInvalidException(
                            "stage " + key + " cannot be shared across tenants");
            }
            for (String name : config.secretRefs().keySet()) {
                slots.add(new Slot(secret(key, name), ResourceType.SECRET));
            }
        }
        return List.copyOf(slots);
    }

    public static PipelineTemplatePortable portable(PipelineTemplate template) {
        requirePortable(template.stages());
        PipelineDefinitionOptions options = template.options();
        List<PipelineTemplatePortable.PortableStage> stages =
                new ArrayList<>(template.stages().size());
        for (PipelineStageSnapshot stage : template.stages()) {
            stages.add(new PipelineTemplatePortable.PortableStage(
                    stage.stageKey(),
                    stage.kind(),
                    stage.positionIndex(),
                    stage.configVersion(),
                    portableConfig(stage),
                    stage.failurePolicy(),
                    stage.runIf(),
                    stage.timeoutSeconds(),
                    stage.enabled(),
                    stage.parallelGroup(),
                    stage.dependsOn(),
                    portableOrchestration(stage.orchestration())));
        }
        return new PipelineTemplatePortable(
                template.name(),
                template.description(),
                options.formatVersion(),
                options.maxParallelStages(),
                options.maxParallelInstances(),
                options.defaultFailurePolicy(),
                options.runTimeoutSeconds(),
                options.parameters(),
                options.concurrency(),
                stages);
    }

    /** Rebinds every placeholder; the caller has already proved coverage and tenant ownership. */
    public static List<PipelineStageSnapshot> bind(List<PipelineStageSnapshot> stages, List<Binding> bindings) {
        Map<String, Binding> byPlaceholder = new LinkedHashMap<>();
        for (Binding binding : bindings == null ? List.<Binding>of() : bindings) {
            byPlaceholder.put(binding.placeholder(), binding);
        }
        List<PipelineStageSnapshot> bound = new ArrayList<>(stages.size());
        for (PipelineStageSnapshot stage : stages) {
            String key = stage.stageKey();
            PipelineStageConfig config = stage.config();
            PipelineStageConfig resolved = new PipelineStageConfig(
                    id(byPlaceholder, config.buildConfigId(), resource(key, "buildConfigId")),
                    id(byPlaceholder, config.scriptId(), resource(key, "scriptId")),
                    id(byPlaceholder, config.agentId(), resource(key, "agentId")),
                    ids(byPlaceholder, config.agentIds(), key, "agentIds"),
                    config.variables(),
                    secrets(byPlaceholder, config.secretRefs(), key),
                    config.environment(),
                    config.upstreamStageKey(),
                    config.upstreamStageKeys(),
                    targets(byPlaceholder, config.targets(), key),
                    id(byPlaceholder, config.preScriptId(), resource(key, "preScriptId")),
                    id(byPlaceholder, config.postScriptId(), resource(key, "postScriptId")),
                    id(byPlaceholder, config.channelId(), resource(key, "channelId")),
                    config.templateId(),
                    List.of(),
                    null,
                    null);
            bound.add(new PipelineStageSnapshot(
                    stage.stageKey(),
                    stage.kind(),
                    stage.positionIndex(),
                    stage.configVersion(),
                    resolved,
                    stage.failurePolicy(),
                    stage.runIf(),
                    stage.timeoutSeconds(),
                    stage.enabled(),
                    stage.parallelGroup(),
                    stage.dependsOn(),
                    stage.orchestration()));
        }
        return List.copyOf(bound);
    }

    public static String resource(String stageKey, String path) {
        return RESOURCE_PREFIX + stageKey + "." + path + SUFFIX;
    }

    public static String secret(String stageKey, String name) {
        return SECRET_PREFIX + stageKey + "." + name + SUFFIX;
    }

    private static void add(List<Slot> slots, UUID id, ResourceType type, String placeholder) {
        if (id != null) {
            slots.add(new Slot(placeholder, type));
        }
    }

    private static PipelineTemplatePortable.PortableStageConfig portableConfig(PipelineStageSnapshot stage) {
        String key = stage.stageKey();
        PipelineStageConfig config = stage.config();
        List<String> agentIds = new ArrayList<>(config.agentIds().size());
        for (int index = 0; index < config.agentIds().size(); index++) {
            agentIds.add(resource(key, "agentIds." + index));
        }
        List<PipelineTemplatePortable.PortableReleaseTarget> targets =
                new ArrayList<>(config.targets().size());
        for (int index = 0; index < config.targets().size(); index++) {
            PipelineReleaseTargetConfig target = config.targets().get(index);
            targets.add(new PipelineTemplatePortable.PortableReleaseTarget(
                    resource(key, "targets." + index + ".agentId"),
                    target.rootId(),
                    target.path(),
                    target.upstreamStageKey()));
        }
        Map<String, String> secretRefs = new LinkedHashMap<>();
        for (String name : config.secretRefs().keySet()) {
            secretRefs.put(name, secret(key, name));
        }
        return new PipelineTemplatePortable.PortableStageConfig(
                texture(config.buildConfigId(), resource(key, "buildConfigId")),
                texture(config.scriptId(), resource(key, "scriptId")),
                texture(config.agentId(), resource(key, "agentId")),
                agentIds,
                config.variables(),
                secretRefs,
                config.environment(),
                config.upstreamStageKey(),
                config.upstreamStageKeys(),
                targets,
                texture(config.preScriptId(), resource(key, "preScriptId")),
                texture(config.postScriptId(), resource(key, "postScriptId")),
                texture(config.channelId(), resource(key, "channelId")),
                config.templateId(),
                List.of(),
                null,
                null);
    }

    private static PipelineStageOrchestration portableOrchestration(PipelineStageOrchestration orchestration) {
        return new PipelineStageOrchestration(
                orchestration.when(),
                orchestration.join(),
                orchestration.retry(),
                orchestration.matrix(),
                orchestration.repeat(),
                null,
                orchestration.outputs(),
                orchestration.concurrencyKey(),
                null,
                orchestration.failurePolicy());
    }

    private static String texture(UUID id, String placeholder) {
        return id == null ? null : placeholder;
    }

    private static UUID id(Map<String, Binding> bindings, UUID current, String placeholder) {
        if (current == null) {
            return null;
        }
        Binding binding = bindings.get(placeholder);
        if (binding == null) {
            throw new PipelineTemplateBindingInvalidException("placeholder " + placeholder + " is not bound");
        }
        return binding.resourceId();
    }

    private static List<UUID> ids(Map<String, Binding> bindings, List<UUID> current, String stageKey, String field) {
        List<UUID> out = new ArrayList<>(current.size());
        for (int index = 0; index < current.size(); index++) {
            out.add(id(bindings, current.get(index), resource(stageKey, field + "." + index)));
        }
        return List.copyOf(out);
    }

    private static Map<String, String> secrets(
            Map<String, Binding> bindings, Map<String, String> current, String stageKey) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : current.entrySet()) {
            Binding binding = bindings.get(secret(stageKey, entry.getKey()));
            if (binding == null) {
                throw new PipelineTemplateBindingInvalidException(
                        "secret " + secret(stageKey, entry.getKey()) + " is not bound");
            }
            out.put(entry.getKey(), binding.resourceId().toString());
        }
        return Map.copyOf(out);
    }

    private static List<PipelineReleaseTargetConfig> targets(
            Map<String, Binding> bindings, List<PipelineReleaseTargetConfig> current, String stageKey) {
        List<PipelineReleaseTargetConfig> out = new ArrayList<>(current.size());
        for (int index = 0; index < current.size(); index++) {
            PipelineReleaseTargetConfig target = current.get(index);
            Binding binding = bindings.get(resource(stageKey, "targets." + index + ".agentId"));
            if (binding == null) {
                throw new PipelineTemplateBindingInvalidException(
                        "placeholder " + resource(stageKey, "targets." + index + ".agentId") + " is not bound");
            }
            out.add(new PipelineReleaseTargetConfig(
                    binding.resourceId(),
                    target.rootId(),
                    target.path(),
                    target.replaceExisting(),
                    target.upstreamStageKey()));
        }
        return List.copyOf(out);
    }

    /** Every placeholder the stages declare, as a set, for exact-coverage checks. */
    public static Set<String> placeholders(List<PipelineStageSnapshot> stages) {
        Set<String> out = new LinkedHashSet<>();
        for (Slot slot : slots(stages)) {
            out.add(slot.placeholder());
        }
        return out;
    }
}
