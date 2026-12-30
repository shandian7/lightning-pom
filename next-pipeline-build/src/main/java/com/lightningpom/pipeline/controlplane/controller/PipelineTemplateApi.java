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
package com.lightningpom.pipeline.controlplane.controller;

import com.lightningpom.core.pipeline.PipelineConcurrency;
import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.pipeline.core.pipeline.PipelineJson;
import com.lightningpom.pipeline.core.pipeline.PipelineRunIf;
import com.lightningpom.pipeline.core.pipeline.PipelineStageConfig;
import com.lightningpom.pipeline.core.pipeline.PipelineStageOrchestration;
import com.lightningpom.pipeline.core.pipeline.PipelineStageSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineTemplate;
import com.lightningpom.pipeline.core.pipeline.PipelineValidator;
import com.lightningpom.pipeline.core.pipeline.StageRefInvalidException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Request/response records, option mapping and stage snapshot assembly for the pipeline-template endpoints.
 * Kept beside the controller (same package) so the controller stays a router and the contract scan still
 * sees every record.
 */
final class PipelineTemplateApi {

    private PipelineTemplateApi() {}

    static PipelineDefinitionOptions options(TemplateOptions body) {
        int formatVersion = body.formatVersion() == null ? 1 : body.formatVersion();
        return new PipelineDefinitionOptions(
                formatVersion,
                body.maxParallelStages() == null ? 8 : body.maxParallelStages(),
                body.maxParallelInstances() == null ? 100 : body.maxParallelInstances(),
                body.defaultFailurePolicy() == null
                        ? (formatVersion == 2 ? PipelineFailurePolicy.STOP_PIPELINE : PipelineFailurePolicy.STOP)
                        : body.defaultFailurePolicy(),
                body.runTimeoutSeconds() == null ? 86400 : body.runTimeoutSeconds(),
                parameters(body.parameters()),
                body.concurrency());
    }

    static List<PipelineParameter> parameters(List<PipelineParameterPayload> parameters) {
        return parameters == null
                ? List.of()
                : parameters.stream().map(PipelineParameterPayload::toCore).toList();
    }

    static List<PipelineStageSnapshot> snapshots(
            List<SavePipelineTemplateStage> input, PipelineDefinitionOptions options) {
        if (input == null) {
            throw new StageRefInvalidException("template stages are required");
        }
        List<PipelineStageSnapshot> out = new ArrayList<>(input.size());
        for (int index = 0; index < input.size(); index++) {
            out.add(stageSnapshot(input.get(index), index, options));
        }
        return List.copyOf(out);
    }

    private static PipelineStageSnapshot stageSnapshot(
            SavePipelineTemplateStage stage, int index, PipelineDefinitionOptions options) {
        if (stage.config() == null || stage.kind() == null) {
            throw new StageRefInvalidException("every template stage needs kind and config");
        }
        String configJson = PipelineJson.writeConfig(stage.config());
        if (configJson.getBytes(StandardCharsets.UTF_8).length > PipelineValidator.MAX_CONFIG_BYTES) {
            throw new StageRefInvalidException("stage config_json exceeds 16 KiB");
        }
        int timeout =
                stage.timeoutSeconds() == null ? defaultTimeout(stage.kind(), stage.config()) : stage.timeoutSeconds();
        return new PipelineStageSnapshot(
                stage.stageKey(),
                stage.kind(),
                stage.positionIndex() == null ? index : stage.positionIndex(),
                stage.configVersion() == null ? 1 : stage.configVersion(),
                stage.config(),
                stage.failurePolicy() == null ? options.defaultFailurePolicy() : stage.failurePolicy(),
                stage.runIf() == null ? PipelineRunIf.ON_SUCCESS : stage.runIf(),
                timeout,
                stage.enabled() == null || stage.enabled(),
                stage.parallelGroup(),
                stage.dependsOn(),
                new PipelineStageOrchestration(
                        stage.when(),
                        stage.join(),
                        stage.retry(),
                        stage.matrix(),
                        stage.repeat(),
                        stage.pipeline(),
                        stage.outputs(),
                        stage.concurrencyKey(),
                        stage.approval()));
    }

    static int defaultTimeout(PipelineStageKind kind, PipelineStageConfig config) {
        if (kind == PipelineStageKind.APPROVAL && config.approvalTimeoutSeconds() != null) {
            return config.approvalTimeoutSeconds();
        }
        return switch (kind) {
            case BUILD -> 2100;
            case SCRIPT, NOTIFY -> 60;
            case RELEASE, PIPELINE -> 3600;
            case APPROVAL -> 3600;
        };
    }

    static PipelineTemplateView view(PipelineTemplate template) {
        PipelineDefinitionOptions options = template.options();
        return new PipelineTemplateView(
                template.id(),
                template.name(),
                template.description(),
                template.templateVersion(),
                options.formatVersion(),
                options.maxParallelStages(),
                options.maxParallelInstances(),
                options.defaultFailurePolicy(),
                options.runTimeoutSeconds(),
                options.parameters().stream().map(PipelineParameterPayload::of).toList(),
                options.concurrency(),
                template.stages().stream().map(PipelineTemplateStageView::from).toList(),
                template.createdAt().toEpochMilli(),
                template.updatedAt().toEpochMilli());
    }
}

interface TemplateOptions {
    Integer formatVersion();

    Integer maxParallelStages();

    Integer maxParallelInstances();

    PipelineFailurePolicy defaultFailurePolicy();

    Integer runTimeoutSeconds();

    List<PipelineParameterPayload> parameters();

    PipelineConcurrency concurrency();
}

record SavePipelineTemplate(
        String name,
        String description,
        Integer formatVersion,
        Integer maxParallelStages,
        Integer maxParallelInstances,
        PipelineFailurePolicy defaultFailurePolicy,
        Integer runTimeoutSeconds,
        List<PipelineParameterPayload> parameters,
        PipelineConcurrency concurrency,
        List<SavePipelineTemplateStage> stages)
        implements TemplateOptions {}

record UpdatePipelineTemplate(
        long expectedVersion,
        String name,
        String description,
        Integer formatVersion,
        Integer maxParallelStages,
        Integer maxParallelInstances,
        PipelineFailurePolicy defaultFailurePolicy,
        Integer runTimeoutSeconds,
        List<PipelineParameterPayload> parameters,
        PipelineConcurrency concurrency,
        List<SavePipelineTemplateStage> stages)
        implements TemplateOptions {}

record InstantiatePipelineTemplate(
        String name,
        String description,
        Boolean enabled,
        List<ResourceBindingPayload> resourceBindings,
        Map<String, Object> parameterValues) {}

record ResourceBindingPayload(
        String placeholder,
        com.lightningpom.pipeline.core.pipeline.PipelineTemplatePortability.ResourceType resourceType,
        String resourceId) {}

record SaveDefinitionTemplate(String name, String description) {}

record PipelineDefinitionReference(UUID id) {}

record PipelineTemplateReference(UUID id) {}

record PipelineTemplateSummaryView(
        UUID id,
        String name,
        String description,
        long templateVersion,
        int formatVersion,
        int maxParallelStages,
        long updatedAtEpochMillis,
        boolean shared) {}

record PipelineTemplateView(
        UUID id,
        String name,
        String description,
        long templateVersion,
        int formatVersion,
        int maxParallelStages,
        int maxParallelInstances,
        PipelineFailurePolicy defaultFailurePolicy,
        int runTimeoutSeconds,
        List<PipelineParameterPayload> parameters,
        PipelineConcurrency concurrency,
        List<PipelineTemplateStageView> stages,
        long createdAtEpochMillis,
        long updatedAtEpochMillis) {}
