package com.lightningpom.pipeline.core.pipeline;

/** The condition/join results, outputs and concurrency key of one stage execution row. */
public record ExecutionResult(String conditionResult, String joinResult, String outputsJson, String concurrencyKey) {}
