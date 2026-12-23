package com.lightningpom.pipeline.core.pipeline;

/** The definition format version and execution mode of one run's execution metadata. */
public record RunFormat(int definitionFormatVersion, PipelineExecutionMode executionMode) {}
