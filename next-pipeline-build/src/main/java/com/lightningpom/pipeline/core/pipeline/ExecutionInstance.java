package com.lightningpom.pipeline.core.pipeline;

/** Which instance of a graph stage this execution row belongs to. */
public record ExecutionInstance(String instanceKey, int instanceIndex, String matrixValuesJson) {}
