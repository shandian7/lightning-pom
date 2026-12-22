package com.lightningpom.pipeline.core.pipeline;

import java.util.List;

/** Warnings and errors raised by one simulation. */
public record SimulationReport(List<String> warnings, List<String> errors) {}
