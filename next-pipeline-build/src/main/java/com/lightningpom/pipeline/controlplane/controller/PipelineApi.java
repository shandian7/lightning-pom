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
import com.lightningpom.core.pipeline.PipelineDagDisabledException;
import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineLimitExceededException;
import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.core.pipeline.PipelineRunStatus;
import com.lightningpom.core.pipeline.PipelineStageKind;
import com.lightningpom.core.pipeline.PipelineTriggerSource;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinition;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionRevision;
import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineDraft;
import com.lightningpom.pipeline.core.pipeline.PipelineJson;
import com.lightningpom.pipeline.core.pipeline.PipelineRunIf;
import com.lightningpom.pipeline.core.pipeline.PipelineStageOrchestration;
import com.lightningpom.pipeline.core.pipeline.StageRefInvalidException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

record SavePipeline(
        String name,
        String description,
        Boolean enabled,
        Integer formatVersion,
        Integer maxParallelStages,
        Integer maxParallelInstances,
        PipelineFailurePolicy defaultFailurePolicy,
        Integer runTimeoutSeconds,
        List<PipelineParameterPayload> parameters,
        PipelineConcurrency concurrency,
        List<SaveStage> stages) {}

record EnabledPipeline(Boolean enabled) {}

record CopyPipeline(String name) {}

record UpgradePipelineFormat(Integer toVersion) {}

record PipelineRevisionView(
        UUID definitionId,
        int version,
        PipelineDefinitionSnapshot definitionSnapshot,
        String changeSummary,
        String createdBy,
        long createdAtEpochMillis) {}

record RestorePipelineRevision(String name, String changeSummary) {}

record SimulatePipeline(
        Map<String, Object> parameters,
        Map<String, String> statuses,
        Map<String, Map<String, Object>> outputs,
        Boolean dryRun) {}

record StartPipelineRun(
        String triggerSource,
        String idempotencyKey,
        Map<String, Object> parameters,
        Integer priority,
        Boolean dryRun) {}

record PipelineRunAccepted(UUID id) {}

record PipelineDefinitionSummaryView(
        UUID id,
        String name,
        boolean enabled,
        int definitionVersion,
        int formatVersion,
        int maxParallelStages,
        boolean graphEditorEnabled,
        PipelineRunStatus lastRunStatus,
        UUID activeRunId,
        Long lastRunAtEpochMillis,
        long updatedAtEpochMillis) {}

record PipelineDefinitionDraftView(
        String name,
        String description,
        boolean enabled,
        int formatVersion,
        int maxParallelStages,
        int maxParallelInstances,
        PipelineFailurePolicy defaultFailurePolicy,
        int runTimeoutSeconds,
        List<PipelineParameterPayload> parameters,
        PipelineConcurrency concurrency,
        List<PipelineStageDefinitionView> stages) {}

record PipelineRunSummaryView(
        UUID id,
        long runNo,
        PipelineRunStatus status,
        PipelineTriggerSource triggerSource,
        Long startedAtEpochMillis,
        Long endedAtEpochMillis) {}

record PipelineRunHistoryView(List<PipelineRunSummaryView> records, long nextBeforeRunNo) {
    public PipelineRunHistoryView {
        records = List.copyOf(records);
    }
}

/** Validation, parsing and view mapping shared by the pipeline definition endpoints. */
final class PipelineApiSupport {

    static final int MAX_IMPORT_BYTES = 4 * 1024 * 1024;

    private PipelineApiSupport() {}

    static Long millis(Instant at) {
        return at == null ? null : at.toEpochMilli();
    }

    static String readImport(MultipartFile file) throws IOException {
        try (InputStream input = file.getInputStream();
                ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) {
                if (output.size() + read > PipelineApiSupport.MAX_IMPORT_BYTES) {
                    throw new PipelineLimitExceededException("pipeline import exceeds 4 MiB");
                }
                output.write(buffer, 0, read);
            }
            return output.toString(StandardCharsets.UTF_8);
        }
    }

    static PipelineDraft draft(PipelineDefinition definition) {
        return new PipelineDraft(
                definition.name(),
                definition.description(),
                definition.enabled(),
                definition.stages().stream().map(PipelineDraft.Stage::from).toList(),
                definition.options());
    }

    static PipelineDraft draft(SavePipeline body) {
        if (body == null || body.stages() == null) {
            throw new StageRefInvalidException("pipeline stages are required");
        }
        int formatVersion = body.formatVersion() == null ? 1 : body.formatVersion();
        PipelineDefinitionOptions options = options(body, formatVersion);
        return new PipelineDraft(
                body.name(),
                body.description(),
                body.enabled() == null || body.enabled(),
                stages(body.stages(), options),
                options);
    }

    private static PipelineDefinitionOptions options(SavePipeline body, int formatVersion) {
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

    private static List<PipelineDraft.Stage> stages(List<SaveStage> declared, PipelineDefinitionOptions options) {
        List<PipelineDraft.Stage> stages = new ArrayList<>();
        for (int index = 0; index < declared.size(); index++) {
            stages.add(stage(index, declared.get(index), options));
        }
        return stages;
    }

    private static PipelineDraft.Stage stage(int index, SaveStage stage, PipelineDefinitionOptions options) {
        if (stage.config() == null || stage.kind() == null) {
            throw new StageRefInvalidException("every stage needs kind and config");
        }
        PipelineFailurePolicy failurePolicy =
                stage.failurePolicy() == null ? options.defaultFailurePolicy() : stage.failurePolicy();
        return new PipelineDraft.Stage(
                stage.stageKey(),
                stage.kind(),
                stage.positionIndex() == null ? index : stage.positionIndex(),
                stage.configVersion() == null ? 1 : stage.configVersion(),
                stage.config(),
                PipelineJson.writeConfig(stage.config()),
                failurePolicy,
                stage.runIf() == null
                        ? (stage.kind() == PipelineStageKind.NOTIFY ? PipelineRunIf.ALWAYS : PipelineRunIf.ON_SUCCESS)
                        : stage.runIf(),
                timeout(stage.kind(), stage.timeoutSeconds()),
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

    static List<PipelineParameter> parameters(List<PipelineParameterPayload> parameters) {
        return parameters == null
                ? List.of()
                : parameters.stream().map(PipelineParameterPayload::toCore).toList();
    }

    static int timeout(PipelineStageKind kind, Integer requested) {
        if (requested != null) {
            return requested;
        }
        return switch (kind) {
            case BUILD -> 2100;
            case SCRIPT, NOTIFY -> 60;
            case RELEASE, PIPELINE -> 3600;
            case APPROVAL -> 3600;
        };
    }

    static void requireGraphEditor(com.lightningpom.core.pipeline.PipelineFeatures features) {
        if (!features.graphEditor()) {
            throw new PipelineDagDisabledException("the pipeline graph editor is disabled");
        }
    }

    static PipelineDefinitionView definitionView(PipelineDefinition definition, boolean graphEditor) {
        PipelineDefinitionOptions options = definition.options();
        return new PipelineDefinitionView(
                definition.id(),
                definition.name(),
                definition.description(),
                definition.enabled(),
                definition.definitionVersion(),
                options.formatVersion(),
                options.maxParallelStages(),
                options.maxParallelInstances(),
                graphEditor,
                options.defaultFailurePolicy(),
                options.runTimeoutSeconds(),
                options.parameters().stream().map(PipelineParameterPayload::of).toList(),
                options.concurrency(),
                definition.nextRunNo(),
                definition.createdAt().toEpochMilli(),
                definition.updatedAt().toEpochMilli(),
                definition.stages().stream()
                        .map(PipelineStageDefinitionView::from)
                        .toList());
    }

    static PipelineRevisionView revisionView(PipelineDefinitionRevision revision, ObjectMapper mapper) {
        PipelineDefinitionSnapshot snapshot;
        try {
            snapshot = mapper.readValue(revision.definitionJson(), PipelineDefinitionSnapshot.class);
        } catch (JacksonException invalid) {
            throw new IllegalStateException("stored pipeline revision is invalid", invalid);
        }
        return new PipelineRevisionView(
                revision.definitionId(),
                revision.version(),
                snapshot,
                revision.changeSummary(),
                revision.createdBy(),
                revision.createdAt().toEpochMilli());
    }

    static PipelineDefinitionDraftView draftView(PipelineDraft draft) {
        PipelineDefinitionOptions options = draft.options();
        return new PipelineDefinitionDraftView(
                draft.name(),
                draft.description(),
                draft.enabled(),
                options.formatVersion(),
                options.maxParallelStages(),
                options.maxParallelInstances(),
                options.defaultFailurePolicy(),
                options.runTimeoutSeconds(),
                options.parameters().stream().map(PipelineParameterPayload::of).toList(),
                options.concurrency(),
                draft.stages().stream().map(PipelineStageDefinitionView::from).toList());
    }
}
