package com.lightningpom.pipeline.controlplane.pipeline;

import com.lightningpom.pipeline.core.pipeline.PipelineDefinitionSnapshot;
import com.lightningpom.pipeline.core.pipeline.PipelineRun;
import java.time.Instant;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** Reads the frozen run facts used by chain conditions and parameter mappings. */
final class PipelineChainPayloads {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private PipelineChainPayloads() {}

    static PipelineDefinitionSnapshot snapshot(PipelineRun run) {
        try {
            return MAPPER.readValue(run.definitionSnapshotJson(), PipelineDefinitionSnapshot.class);
        } catch (JacksonException | IllegalArgumentException _) {
            return null;
        }
    }

    static Map<String, Object> context(PipelineRun run, Instant now) {
        try {
            Map<String, Object> context = new LinkedHashMap<>();
            context.put("params", MAPPER.readValue(run.execution().parametersJson(), Map.class));
            context.put("outputs", MAPPER.readValue(run.execution().outputsJson(), Map.class));
            context.put(
                    "run",
                    Map.of(
                            "id", run.id().toString(),
                            "trigger", run.triggerSource().name(),
                            "chainDepth", run.execution().chainDepth()));
            context.put(
                    "system",
                    Map.of(
                            "now",
                            now.toEpochMilli(),
                            "timezone",
                            ZoneId.systemDefault().getId()));
            return context;
        } catch (JacksonException | IllegalArgumentException _) {
            return null;
        }
    }
}
