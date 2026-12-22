package com.lightningpom.pipeline.core.pipeline;

import java.util.Map;

/** Portable variables, secret references and environment of one template stage config. */
public record PortableStageEnvironment(
        Map<String, String> variables, Map<String, String> secretRefs, Map<String, String> environment) {}
