package com.lightningpom.core.pipeline;

import java.util.Objects;

/** A directed dependency edge from one stage to another. */
public record PipelineDependency(String stageKey, String when) {

    public PipelineDependency {
        Objects.requireNonNull(stageKey, "stageKey");
        when = when == null || when.isBlank() ? "SUCCESS" : when;
    }
}
