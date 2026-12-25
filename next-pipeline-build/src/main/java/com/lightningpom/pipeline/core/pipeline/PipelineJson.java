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

import com.lightningpom.core.pipeline.PipelineApprovalPolicy;
import com.lightningpom.core.pipeline.PipelineConcurrency;
import com.lightningpom.core.pipeline.PipelineDefinitionOptions;
import com.lightningpom.core.pipeline.PipelineDependency;
import com.lightningpom.core.pipeline.PipelineFailurePolicy;
import com.lightningpom.core.pipeline.PipelineJoin;
import com.lightningpom.core.pipeline.PipelineParameter;
import com.lightningpom.core.pipeline.PipelineReleaseTargetConfig;
import com.lightningpom.core.pipeline.PipelineRetry;
import com.lightningpom.core.pipeline.PipelineSubPipeline;
import java.util.List;
import java.util.Map;

/** Minimal deterministic JSON writer for immutable pipeline snapshots; parsing stays at the adapter boundary. */
public final class PipelineJson {

    private PipelineJson() {}

    public static String writeSnapshot(PipelineDefinitionSnapshot snapshot) {
        StringBuilder out = new StringBuilder(512);
        out.append("{\"name\":")
                .append(PipelineJsonWriter.quote(snapshot.name()))
                .append(",\"description\":")
                .append(PipelineJsonWriter.quote(snapshot.description()))
                .append(",\"enabled\":")
                .append(snapshot.enabled())
                .append(",\"definitionVersion\":")
                .append(snapshot.definitionVersion())
                .append(",\"executionMode\":")
                .append(PipelineJsonWriter.quote(snapshot.executionMode().name()))
                .append(",\"deliveryFailureAffectsRun\":")
                .append(snapshot.deliveryFailureAffectsRun());
        if (snapshot.options().formatVersion() == 2) {
            out.append(",\"options\":");
            out.append(writeDefinitionOptions(snapshot.options()));
        }
        out.append(",\"stages\":");
        appendStages(out, snapshot.stages());
        return out.append('}').toString();
    }

    public static String writeStages(List<PipelineStageSnapshot> stages) {
        StringBuilder out = new StringBuilder(Math.max(2, stages.size() * 256));
        appendStages(out, stages);
        return out.toString();
    }

    private static void appendStages(StringBuilder out, List<PipelineStageSnapshot> stages) {
        out.append('[');
        for (int index = 0; index < stages.size(); index++) {
            if (index > 0) {
                out.append(',');
            }
            writeStage(out, stages.get(index));
        }
        out.append(']');
    }

    public static String writeConfig(PipelineStageConfig config) {
        StringBuilder out = new StringBuilder(256);
        out.append('{');
        PipelineJsonWriter.field(out, "buildConfigId", config.buildConfigId());
        PipelineJsonWriter.field(out, "scriptId", config.scriptId());
        PipelineJsonWriter.field(out, "agentId", config.agentId());
        PipelineJsonWriter.uuids(out, "agentIds", config.agentIds());
        PipelineJsonWriter.map(out, "variables", config.variables());
        PipelineJsonWriter.map(out, "secretRefs", config.secretRefs());
        PipelineJsonWriter.map(out, "environment", config.environment());
        PipelineJsonWriter.field(out, "upstreamStageKey", config.upstreamStageKey());
        PipelineJsonWriter.strings(out, "upstreamStageKeys", config.upstreamStageKeys());
        // `targets` is not a trailing field: it is preceded by fields that may all be absent (a NOTIFY config
        // has none of buildConfigId/scriptId/agentId/upstreamStageKey), so the comma is conditional. An
        // unconditional one produced `{,"targets":[]...}` - valid to the writer, unreadable to every parser,
        // which turned any pipeline containing a NOTIFY stage into SNAPSHOT_INVALID at execution time.
        if (out.charAt(out.length() - 1) != '{') {
            out.append(',');
        }
        out.append("\"targets\":[");
        List<PipelineReleaseTargetConfig> targets = config.targets();
        for (int index = 0; index < targets.size(); index++) {
            if (index > 0) {
                out.append(',');
            }
            PipelineReleaseTargetConfig target = targets.get(index);
            out.append("{\"agentId\":")
                    .append(PipelineJsonWriter.quote(target.agentId().toString()))
                    .append(",\"rootId\":")
                    .append(PipelineJsonWriter.quote(target.rootId()))
                    .append(",\"path\":")
                    .append(PipelineJsonWriter.quote(target.path()))
                    .append(",\"replaceExisting\":")
                    .append(target.replaceExisting())
                    .append(",\"upstreamStageKey\":")
                    .append(PipelineJsonWriter.quote(target.upstreamStageKey()))
                    .append('}');
        }
        out.append(']');
        PipelineJsonWriter.field(out, "preScriptId", config.preScriptId());
        PipelineJsonWriter.field(out, "postScriptId", config.postScriptId());
        PipelineJsonWriter.field(out, "channelId", config.channelId());
        PipelineJsonWriter.field(out, "templateId", config.templateId());
        PipelineJsonWriter.uuids(out, "approverIds", config.approverIds());
        PipelineJsonWriter.field(out, "approvalTimeoutSeconds", config.approvalTimeoutSeconds());
        PipelineJsonWriter.field(out, "approvalTimeoutAction", config.approvalTimeoutAction());
        return out.append('}').toString();
    }

    private static void writeStage(StringBuilder out, PipelineStageSnapshot stage) {
        out.append("{\"stageKey\":")
                .append(PipelineJsonWriter.quote(stage.stageKey()))
                .append(",\"kind\":")
                .append(PipelineJsonWriter.quote(stage.kind().name()))
                .append(",\"positionIndex\":")
                .append(stage.positionIndex())
                .append(",\"configVersion\":")
                .append(stage.configVersion())
                .append(",\"config\":")
                .append(writeConfig(stage.config()))
                .append(",\"failurePolicy\":")
                .append(PipelineJsonWriter.quote(stage.failurePolicy().name()))
                .append(",\"runIf\":")
                .append(PipelineJsonWriter.quote(stage.runIf().name()))
                .append(",\"timeoutSeconds\":")
                .append(stage.timeoutSeconds())
                .append(",\"enabled\":")
                .append(stage.enabled())
                .append(",\"parallelGroup\":")
                .append(PipelineJsonWriter.quote(stage.parallelGroup()));
        if (!stage.dependsOn().isEmpty()) {
            out.append(",\"dependsOn\":");
            out.append(writeDependencies(stage.dependsOn()));
        }
        if (hasOrchestration(stage.orchestration()) || requiresFailurePolicyProjection(stage.failurePolicy())) {
            out.append(",\"orchestration\":");
            out.append(writeStageOrchestration(stage.orchestration(), stage.failurePolicy()));
        }
        out.append('}');
    }

    public static String writeDefinitionOptions(PipelineDefinitionOptions options) {
        StringBuilder out = new StringBuilder(256);
        out.append('{');
        PipelineJsonWriter.field(out, "formatVersion", options.formatVersion());
        PipelineJsonWriter.field(out, "maxParallelStages", options.maxParallelStages());
        PipelineJsonWriter.field(out, "maxParallelInstances", options.maxParallelInstances());
        PipelineJsonWriter.field(
                out, "defaultFailurePolicy", options.defaultFailurePolicy().name());
        PipelineJsonWriter.field(out, "runTimeoutSeconds", options.runTimeoutSeconds());
        if (!options.parameters().isEmpty()) {
            PipelineJsonWriter.rawField(out, "parameters", writeParameters(options.parameters()));
        }
        if (options.concurrency() != null) {
            PipelineJsonWriter.rawField(out, "concurrency", writeConcurrency(options.concurrency()));
        }
        return out.append('}').toString();
    }

    public static String writeParameters(List<PipelineParameter> parameters) {
        StringBuilder out = new StringBuilder(Math.max(2, parameters.size() * 128));
        out.append('[');
        for (int index = 0; index < parameters.size(); index++) {
            if (index > 0) {
                out.append(',');
            }
            PipelineParameter parameter = parameters.get(index);
            out.append('{');
            PipelineJsonWriter.field(out, "name", parameter.name());
            PipelineJsonWriter.field(out, "type", parameter.type().name());
            PipelineJsonWriter.field(out, "required", parameter.required());
            if (parameter.defaultValue() != null) {
                PipelineJsonWriter.rawField(out, "default", writeValue(parameter.defaultValue()));
            }
            if (!parameter.enumValues().isEmpty()) {
                PipelineJsonWriter.rawField(out, "enum", writeValue(parameter.enumValues()));
            }
            if (!parameter.description().isEmpty()) {
                PipelineJsonWriter.field(out, "description", parameter.description());
            }
            PipelineJsonWriter.field(out, "secret", parameter.secret());
            out.append('}');
        }
        return out.append(']').toString();
    }

    public static String writeConcurrency(PipelineConcurrency concurrency) {
        StringBuilder out = new StringBuilder(160);
        out.append('{');
        PipelineJsonWriter.field(out, "key", concurrency.key());
        PipelineJsonWriter.field(out, "maxActiveRuns", concurrency.maxActiveRuns());
        PipelineJsonWriter.field(out, "maxActiveStages", concurrency.maxActiveStages());
        PipelineJsonWriter.field(out, "onLimit", concurrency.onLimit().name());
        PipelineJsonWriter.field(out, "queueTtlSeconds", concurrency.queueTtlSeconds());
        PipelineJsonWriter.field(out, "priority", concurrency.priority());
        return out.append('}').toString();
    }

    public static String writeDependencies(List<PipelineDependency> dependencies) {
        StringBuilder out = new StringBuilder(Math.max(2, dependencies.size() * 64));
        out.append('[');
        for (int index = 0; index < dependencies.size(); index++) {
            if (index > 0) {
                out.append(',');
            }
            PipelineDependency dependency = dependencies.get(index);
            out.append("{\"stageKey\":").append(PipelineJsonWriter.quote(dependency.stageKey()));
            out.append(",\"when\":")
                    .append(PipelineJsonWriter.quote(dependency.when()))
                    .append('}');
        }
        return out.append(']').toString();
    }

    public static String writeStageOrchestration(PipelineStageOrchestration orchestration) {
        return writeStageOrchestration(orchestration, null);
    }

    public static String writeStageOrchestration(
            PipelineStageOrchestration orchestration, PipelineFailurePolicy failurePolicy) {
        StringBuilder out = new StringBuilder(256);
        out.append('{');
        PipelineJsonWriter.field(out, "when", orchestration.when());
        PipelineJoin join = orchestration.join();
        if (join != null && join.declared()) {
            StringBuilder value = new StringBuilder(96);
            value.append('{');
            PipelineJsonWriter.field(value, "mode", join.mode().name());
            PipelineJsonWriter.field(value, "quorum", join.quorum());
            PipelineJsonWriter.field(value, "cancelRemaining", join.cancelRemaining());
            PipelineJsonWriter.rawField(out, "join", value.append('}').toString());
        }
        if (orchestration.retry() != null) {
            PipelineRetry retry = orchestration.retry();
            StringBuilder value = new StringBuilder(160);
            value.append('{');
            PipelineJsonWriter.field(value, "maxAttempts", retry.maxAttempts());
            PipelineJsonWriter.field(value, "backoff", retry.backoff().name());
            PipelineJsonWriter.field(value, "initialDelaySeconds", retry.initialDelaySeconds());
            PipelineJsonWriter.field(value, "maxDelaySeconds", retry.maxDelaySeconds());
            PipelineJsonWriter.rawField(
                    value,
                    "retryOn",
                    writeValue(retry.retryOn().stream().map(Enum::name).toList()));
            PipelineJsonWriter.field(value, "retryIf", retry.retryIf());
            PipelineJsonWriter.rawField(out, "retry", value.append('}').toString());
        }
        if (orchestration.matrix() != null) {
            PipelineJsonWriter.rawField(out, "matrix", writeMatrix(orchestration.matrix()));
        }
        if (orchestration.repeat() != null) {
            PipelineJsonWriter.rawField(out, "repeat", writeRepeat(orchestration.repeat()));
        }
        if (orchestration.pipeline() != null) {
            PipelineJsonWriter.rawField(out, "pipeline", writeSubPipeline(orchestration.pipeline()));
        }
        if (!orchestration.outputs().isEmpty()) {
            PipelineJsonWriter.rawField(out, "outputs", writeOutputs(orchestration.outputs()));
        }
        PipelineJsonWriter.field(out, "concurrencyKey", orchestration.concurrencyKey());
        if (orchestration.approval() != null) {
            PipelineApprovalPolicy approval = orchestration.approval();
            StringBuilder value = new StringBuilder(96);
            value.append('{');
            PipelineJsonWriter.field(value, "scope", approval.scope().name());
            PipelineJsonWriter.field(value, "quorum", approval.quorum());
            PipelineJsonWriter.field(value, "onReject", approval.onReject());
            PipelineJsonWriter.rawField(out, "approval", value.append('}').toString());
        }
        if (requiresFailurePolicyProjection(failurePolicy)) {
            PipelineJsonWriter.field(out, "failurePolicy", failurePolicy.name());
        }
        return out.append('}').toString();
    }

    private static String writeMatrix(PipelineMatrix matrix) {
        StringBuilder out = new StringBuilder(256);
        out.append('{');
        PipelineJsonWriter.rawField(out, "axes", writeValue(matrix.axes()));
        if (!matrix.include().isEmpty()) {
            PipelineJsonWriter.rawField(out, "include", writeValue(matrix.include()));
        }
        if (!matrix.exclude().isEmpty()) {
            PipelineJsonWriter.rawField(out, "exclude", writeValue(matrix.exclude()));
        }
        PipelineJsonWriter.field(out, "maxInstances", matrix.maxInstances());
        PipelineJsonWriter.field(out, "failureMode", matrix.failureMode().name());
        PipelineJsonWriter.field(out, "quorum", matrix.quorum());
        PipelineJsonWriter.field(out, "maxFailures", matrix.maxFailures());
        PipelineJsonWriter.field(out, "collect", matrix.collect().name());
        return out.append('}').toString();
    }

    private static String writeRepeat(PipelineRepeat repeat) {
        StringBuilder out = new StringBuilder(192);
        out.append('{');
        PipelineJsonWriter.field(out, "mode", repeat.mode().name());
        PipelineJsonWriter.field(out, "items", repeat.items());
        PipelineJsonWriter.field(out, "when", repeat.when());
        PipelineJsonWriter.field(out, "breakWhen", repeat.breakWhen());
        PipelineJsonWriter.field(out, "maxIterations", repeat.maxIterations());
        PipelineJsonWriter.field(out, "maxParallel", repeat.maxParallel());
        PipelineJsonWriter.field(out, "collect", repeat.collect());
        PipelineJsonWriter.field(out, "failureMode", repeat.failureMode().name());
        PipelineJsonWriter.field(out, "maxFailures", repeat.maxFailures());
        return out.append('}').toString();
    }

    private static String writeSubPipeline(PipelineSubPipeline pipeline) {
        StringBuilder out = new StringBuilder(192);
        out.append('{');
        PipelineJsonWriter.field(out, "definitionId", pipeline.definitionId());
        PipelineJsonWriter.field(out, "version", pipeline.version());
        PipelineJsonWriter.field(out, "mode", pipeline.mode().name());
        if (!pipeline.parameters().isEmpty()) {
            PipelineJsonWriter.rawField(out, "parameters", writeValue(pipeline.parameters()));
        }
        if (!pipeline.outputMapping().isEmpty()) {
            PipelineJsonWriter.rawField(out, "outputMapping", writeValue(pipeline.outputMapping()));
        }
        if (!pipeline.artifactMapping().isEmpty()) {
            PipelineJsonWriter.rawField(out, "artifactMapping", writeValue(pipeline.artifactMapping()));
        }
        PipelineJsonWriter.field(out, "cancelChildren", pipeline.cancelChildren());
        return out.append('}').toString();
    }

    private static String writeOutputs(List<PipelineOutput> outputs) {
        StringBuilder out = new StringBuilder(Math.max(2, outputs.size() * 128));
        out.append('[');
        for (int index = 0; index < outputs.size(); index++) {
            if (index > 0) {
                out.append(',');
            }
            PipelineOutput output = outputs.get(index);
            out.append('{');
            PipelineJsonWriter.field(out, "name", output.name());
            PipelineJsonWriter.field(out, "type", output.type().name());
            PipelineJsonWriter.field(out, "from", output.from());
            PipelineJsonWriter.field(out, "secret", output.secret());
            PipelineJsonWriter.field(out, "description", output.description());
            if (!output.schema().isEmpty()) {
                PipelineJsonWriter.rawField(out, "schema", writeValue(output.schema()));
            }
            PipelineJsonWriter.field(out, "collect", output.collect().name());
            out.append('}');
        }
        return out.append(']').toString();
    }

    public static String writeValue(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof String || value instanceof Enum<?>) {
            return PipelineJsonWriter.quote(value.toString());
        }
        if (value instanceof Boolean || value instanceof Number) {
            return value.toString();
        }
        if (value instanceof Map<?, ?> map) {
            StringBuilder out = new StringBuilder(128);
            out.append('{');
            map.entrySet().stream()
                    .map(entry -> Map.entry(String.valueOf(entry.getKey()), entry.getValue()))
                    .sorted(Map.Entry.comparingByKey())
                    .forEach(entry -> {
                        PipelineJsonWriter.comma(out);
                        out.append(PipelineJsonWriter.quote(entry.getKey()))
                                .append(':')
                                .append(writeValue(entry.getValue()));
                    });
            return out.append('}').toString();
        }
        if (value instanceof Iterable<?> values) {
            StringBuilder out = new StringBuilder(128);
            out.append('[');
            boolean first = true;
            for (Object item : values) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                out.append(writeValue(item));
            }
            return out.append(']').toString();
        }
        throw new IllegalArgumentException(
                "unsupported JSON value " + value.getClass().getName());
    }

    private static boolean requiresFailurePolicyProjection(PipelineFailurePolicy failurePolicy) {
        return failurePolicy == PipelineFailurePolicy.STOP_PIPELINE
                || failurePolicy == PipelineFailurePolicy.STOP_BRANCH;
    }

    private static boolean hasOrchestration(PipelineStageOrchestration orchestration) {
        return orchestration != null
                && (orchestration.when() != null
                        || orchestration.join().declared()
                        || orchestration.retry() != null
                        || orchestration.matrix() != null
                        || orchestration.repeat() != null
                        || orchestration.pipeline() != null
                        || !orchestration.outputs().isEmpty()
                        || orchestration.concurrencyKey() != null
                        || orchestration.approval() != null);
    }
}
