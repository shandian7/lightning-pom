package com.lightningpom.pipeline.core.pipeline;

import java.util.List;

/** Non-persistent outcome of the explicit v2 validation endpoint. */
public record PipelineValidationResult(boolean valid, int formatVersion, List<String> warnings) {
    public PipelineValidationResult {
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
    }

    public static PipelineValidationResult valid(int formatVersion) {
        return new PipelineValidationResult(true, formatVersion, List.of());
    }
}
