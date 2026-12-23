package com.lightningpom.core.pipeline;

import java.util.List;
import java.util.Objects;

/** One typed trigger parameter declared by a v2 pipeline definition. */
public record PipelineParameter(
        String name,
        Type type,
        boolean required,
        Object defaultValue,
        List<String> enumValues,
        String description,
        boolean secret) {

    public enum Type {
        STRING,
        NUMBER,
        BOOLEAN,
        JSON,
        SECRET
    }

    public PipelineParameter {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(type, "type");
        enumValues = enumValues == null ? List.of() : List.copyOf(enumValues);
        description = description == null ? "" : description;
        secret = type == Type.SECRET;
    }
}
