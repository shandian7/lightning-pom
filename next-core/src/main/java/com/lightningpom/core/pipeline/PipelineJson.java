package com.lightningpom.core.pipeline;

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
                .append(",\"deliveryFailureAffectsRun\":")
                .append(snapshot.deliveryFailureAffectsRun())
                .append(",\"stages\":");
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
                .append(quote(stage.parallelGroup()))
                .append('}');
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
                        out.append(String.format("\\u%04x", (int) current));
                    } else {
                        out.append(current);
                    }
                }
            }
        }
        return out.append('\"').toString();
    }
}
