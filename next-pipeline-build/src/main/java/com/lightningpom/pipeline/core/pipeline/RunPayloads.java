package com.lightningpom.pipeline.core.pipeline;

/** Stored parameters/outputs JSON and the run's concurrency key. */
public record RunPayloads(String parametersJson, String outputsJson, String concurrencyKey) {}
