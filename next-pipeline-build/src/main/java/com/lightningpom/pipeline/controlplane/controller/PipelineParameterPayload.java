package com.lightningpom.pipeline.controlplane.controller;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.lightningpom.core.pipeline.PipelineParameter;
import java.util.List;

/** HTTP shape for a pipeline parameter; the public JSON field is named {@code enum}. */
public record PipelineParameterPayload(
        String name,
        PipelineParameter.Type type,
        boolean required,
        Object defaultValue,
        @JsonProperty("enum") List<String> enumValues,
        String description,
        boolean secret) {

    public PipelineParameterPayload {
        enumValues = enumValues == null ? List.of() : List.copyOf(enumValues);
        description = description == null ? "" : description;
    }

    public static PipelineParameterPayload of(PipelineParameter parameter) {
        return new PipelineParameterPayload(
                parameter.name(),
                parameter.type(),
                parameter.required(),
                parameter.defaultValue(),
                parameter.enumValues(),
                parameter.description(),
                parameter.secret());
    }

    public PipelineParameter toCore() {
        return new PipelineParameter(name, type, required, defaultValue, enumValues, description, secret);
    }
}
