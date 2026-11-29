package com.lightningpom.core.pipeline;

import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Minimal deterministic JSON writer for immutable pipeline snapshots; parsing stays at the adapter boundary. */
public final class PipelineJson {

    private PipelineJson() {}

    public static String writeSnapshot(PipelineDefinitionSnapshot snapshot) {
        StringBuilder out = new StringBuilder(512);
        out.append("{\"name\":")
                .append(quote(snapshot.name()))
                .append(",\"description\":")
                .append(quote(snapshot.description()))
                .append(",\"enabled\":")
                .append(snapshot.enabled())
                .append(",\"definitionVersion\":")
                .append(snapshot.definitionVersion())
                .append(",\"executionMode\":")
                .append(quote(snapshot.executionMode().name()))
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
        field(out, "buildConfigId", config.buildConfigId());
        field(out, "scriptId", config.scriptId());
        field(out, "agentId", config.agentId());
        uuids(out, "agentIds", config.agentIds());
        map(out, "variables", config.variables());
        map(out, "secretRefs", config.secretRefs());
        map(out, "environment", config.environment());
        field(out, "upstreamStageKey", config.upstreamStageKey());
        strings(out, "upstreamStageKeys", config.upstreamStageKeys());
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
                    .append(quote(target.agentId().toString()))
                    .append(",\"rootId\":")
                    .append(quote(target.rootId()))
                    .append(",\"path\":")
                    .append(quote(target.path()))
                    .append(",\"replaceExisting\":")
                    .append(target.replaceExisting())
                    .append(",\"upstreamStageKey\":")
                    .append(quote(target.upstreamStageKey()))
                    .append('}');
        }
        out.append(']');
        field(out, "preScriptId", config.preScriptId());
        field(out, "postScriptId", config.postScriptId());
        field(out, "channelId", config.channelId());
        field(out, "templateId", config.templateId());
        uuids(out, "approverIds", config.approverIds());
        field(out, "approvalTimeoutSeconds", config.approvalTimeoutSeconds());
        field(out, "approvalTimeoutAction", config.approvalTimeoutAction());
        return out.append('}').toString();
    }

    private static void writeStage(StringBuilder out, PipelineStageSnapshot stage) {
        out.append("{\"stageKey\":")
                .append(quote(stage.stageKey()))
                .append(",\"kind\":")
                .append(quote(stage.kind().name()))
                .append(",\"positionIndex\":")
                .append(stage.positionIndex())
                .append(",\"configVersion\":")
                .append(stage.configVersion())
                .append(",\"config\":")
                .append(writeConfig(stage.config()))
                .append(",\"failurePolicy\":")
                .append(quote(stage.failurePolicy().name()))
                .append(",\"runIf\":")
                .append(quote(stage.runIf().name()))
                .append(",\"timeoutSeconds\":")
                .append(stage.timeoutSeconds())
                .append(",\"enabled\":")
                .append(stage.enabled())
                .append(",\"parallelGroup\":")
                .append(quote(stage.parallelGroup()));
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
        field(out, "formatVersion", options.formatVersion());
        field(out, "maxParallelStages", options.maxParallelStages());
        field(out, "maxParallelInstances", options.maxParallelInstances());
        field(out, "defaultFailurePolicy", options.defaultFailurePolicy().name());
        field(out, "runTimeoutSeconds", options.runTimeoutSeconds());
        if (!options.parameters().isEmpty()) {
            rawField(out, "parameters", writeParameters(options.parameters()));
        }
        if (options.concurrency() != null) {
            rawField(out, "concurrency", writeConcurrency(options.concurrency()));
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
            field(out, "name", parameter.name());
            field(out, "type", parameter.type().name());
            field(out, "required", parameter.required());
            if (parameter.defaultValue() != null) {
                rawField(out, "default", writeValue(parameter.defaultValue()));
            }
            if (!parameter.enumValues().isEmpty()) {
                rawField(out, "enum", writeValue(parameter.enumValues()));
            }
            if (!parameter.description().isEmpty()) {
                field(out, "description", parameter.description());
            }
            field(out, "secret", parameter.secret());
            out.append('}');
        }
        return out.append(']').toString();
    }

    public static String writeConcurrency(PipelineConcurrency concurrency) {
        StringBuilder out = new StringBuilder(160);
        out.append('{');
        field(out, "key", concurrency.key());
        field(out, "maxActiveRuns", concurrency.maxActiveRuns());
        field(out, "maxActiveStages", concurrency.maxActiveStages());
        field(out, "onLimit", concurrency.onLimit().name());
        field(out, "queueTtlSeconds", concurrency.queueTtlSeconds());
        field(out, "priority", concurrency.priority());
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
            out.append("{\"stageKey\":").append(quote(dependency.stageKey()));
            out.append(",\"when\":").append(quote(dependency.when())).append('}');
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
        field(out, "when", orchestration.when());
        PipelineJoin join = orchestration.join();
        if (join != null && (join.mode() != PipelineJoin.Mode.ALL || join.quorum() != null || join.cancelRemaining())) {
            StringBuilder value = new StringBuilder(96);
            value.append('{');
            field(value, "mode", join.mode().name());
            field(value, "quorum", join.quorum());
            field(value, "cancelRemaining", join.cancelRemaining());
            rawField(out, "join", value.append('}').toString());
        }
        if (orchestration.retry() != null) {
            PipelineRetry retry = orchestration.retry();
            StringBuilder value = new StringBuilder(160);
            value.append('{');
            field(value, "maxAttempts", retry.maxAttempts());
            field(value, "backoff", retry.backoff().name());
            field(value, "initialDelaySeconds", retry.initialDelaySeconds());
            field(value, "maxDelaySeconds", retry.maxDelaySeconds());
            rawField(
                    value,
                    "retryOn",
                    writeValue(retry.retryOn().stream().map(Enum::name).toList()));
            field(value, "retryIf", retry.retryIf());
            rawField(out, "retry", value.append('}').toString());
        }
        if (orchestration.matrix() != null) {
            rawField(out, "matrix", writeMatrix(orchestration.matrix()));
        }
        if (orchestration.repeat() != null) {
            rawField(out, "repeat", writeRepeat(orchestration.repeat()));
        }
        if (orchestration.pipeline() != null) {
            rawField(out, "pipeline", writeSubPipeline(orchestration.pipeline()));
        }
        if (!orchestration.outputs().isEmpty()) {
            rawField(out, "outputs", writeOutputs(orchestration.outputs()));
        }
        field(out, "concurrencyKey", orchestration.concurrencyKey());
        if (orchestration.approval() != null) {
            PipelineApprovalPolicy approval = orchestration.approval();
            StringBuilder value = new StringBuilder(96);
            value.append('{');
            field(value, "scope", approval.scope().name());
            field(value, "quorum", approval.quorum());
            field(value, "onReject", approval.onReject());
            rawField(out, "approval", value.append('}').toString());
        }
        if (requiresFailurePolicyProjection(failurePolicy)) {
            field(out, "failurePolicy", failurePolicy.name());
        }
        return out.append('}').toString();
    }

    private static String writeMatrix(PipelineMatrix matrix) {
        StringBuilder out = new StringBuilder(256);
        out.append('{');
        rawField(out, "axes", writeValue(matrix.axes()));
        if (!matrix.include().isEmpty()) {
            rawField(out, "include", writeValue(matrix.include()));
        }
        if (!matrix.exclude().isEmpty()) {
            rawField(out, "exclude", writeValue(matrix.exclude()));
        }
        field(out, "maxInstances", matrix.maxInstances());
        field(out, "failureMode", matrix.failureMode().name());
        field(out, "quorum", matrix.quorum());
        field(out, "maxFailures", matrix.maxFailures());
        field(out, "collect", matrix.collect().name());
        return out.append('}').toString();
    }

    private static String writeRepeat(PipelineRepeat repeat) {
        StringBuilder out = new StringBuilder(192);
        out.append('{');
        field(out, "mode", repeat.mode().name());
        field(out, "items", repeat.items());
        field(out, "when", repeat.when());
        field(out, "breakWhen", repeat.breakWhen());
        field(out, "maxIterations", repeat.maxIterations());
        field(out, "maxParallel", repeat.maxParallel());
        field(out, "collect", repeat.collect());
        field(out, "failureMode", repeat.failureMode().name());
        field(out, "maxFailures", repeat.maxFailures());
        return out.append('}').toString();
    }

    private static String writeSubPipeline(PipelineSubPipeline pipeline) {
        StringBuilder out = new StringBuilder(192);
        out.append('{');
        field(out, "definitionId", pipeline.definitionId());
        field(out, "version", pipeline.version());
        field(out, "mode", pipeline.mode().name());
        if (!pipeline.parameters().isEmpty()) {
            rawField(out, "parameters", writeValue(pipeline.parameters()));
        }
        if (!pipeline.outputMapping().isEmpty()) {
            rawField(out, "outputMapping", writeValue(pipeline.outputMapping()));
        }
        if (!pipeline.artifactMapping().isEmpty()) {
            rawField(out, "artifactMapping", writeValue(pipeline.artifactMapping()));
        }
        field(out, "cancelChildren", pipeline.cancelChildren());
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
            field(out, "name", output.name());
            field(out, "type", output.type().name());
            field(out, "from", output.from());
            field(out, "secret", output.secret());
            field(out, "description", output.description());
            if (!output.schema().isEmpty()) {
                rawField(out, "schema", writeValue(output.schema()));
            }
            field(out, "collect", output.collect().name());
            out.append('}');
        }
        return out.append(']').toString();
    }

    public static String writeValue(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof String || value instanceof Enum<?>) {
            return quote(value.toString());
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
                        comma(out);
                        out.append(quote(entry.getKey())).append(':').append(writeValue(entry.getValue()));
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
                        || orchestration.join().mode() != PipelineJoin.Mode.ALL
                        || orchestration.join().quorum() != null
                        || orchestration.join().cancelRemaining()
                        || orchestration.retry() != null
                        || orchestration.matrix() != null
                        || orchestration.repeat() != null
                        || orchestration.pipeline() != null
                        || !orchestration.outputs().isEmpty()
                        || orchestration.concurrencyKey() != null
                        || orchestration.approval() != null);
    }

    private static void rawField(StringBuilder out, String name, String json) {
        comma(out);
        out.append(quote(name)).append(':').append(json);
    }

    private static void uuids(StringBuilder out, String name, List<UUID> values) {
        if (values.isEmpty()) {
            return;
        }
        comma(out);
        out.append(quote(name)).append(":[");
        for (int index = 0; index < values.size(); index++) {
            if (index > 0) {
                out.append(',');
            }
            out.append(quote(values.get(index).toString()));
        }
        out.append(']');
    }

    private static void strings(StringBuilder out, String name, List<String> values) {
        if (values.isEmpty()) {
            return;
        }
        comma(out);
        out.append(quote(name)).append(":[");
        for (int index = 0; index < values.size(); index++) {
            if (index > 0) {
                out.append(',');
            }
            out.append(quote(values.get(index)));
        }
        out.append(']');
    }

    private static void comma(StringBuilder out) {
        if (out.charAt(out.length() - 1) != '{') {
            out.append(',');
        }
    }

    private static void field(StringBuilder out, String name, Object value) {
        if (value == null) {
            return;
        }
        if (out.charAt(out.length() - 1) != '{') {
            out.append(',');
        }
        out.append(quote(name))
                .append(':')
                .append(value instanceof UUID || value instanceof String ? quote(value.toString()) : value);
    }

    private static void map(StringBuilder out, String name, Map<String, String> values) {
        if (values.isEmpty()) {
            return;
        }
        if (out.charAt(out.length() - 1) != '{') {
            out.append(',');
        }
        out.append(quote(name)).append(":{");
        boolean first = true;
        for (Map.Entry<String, String> entry : values.entrySet()) {
            if (!first) {
                out.append(',');
            }
            first = false;
            out.append(quote(entry.getKey())).append(':').append(quote(entry.getValue()));
        }
        out.append('}');
    }

    private static String quote(String value) {
        if (value == null) {
            return "null";
        }
        StringBuilder out = new StringBuilder(value.length() + 16).append('\"');
        for (int index = 0; index < value.length(); index++) {
            char current = value.charAt(index);
            switch (current) {
                case '\"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (current < 0x20) {
                        out.append("\\u").append(HexFormat.of().toHexDigits(current));
                    } else {
                        out.append(current);
                    }
                }
            }
        }
        return out.append('\"').toString();
    }
}
