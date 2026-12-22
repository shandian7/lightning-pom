package com.lightningpom.pipeline.core.pipeline;

import java.util.Map;

/** Variables, secret references and environment of one stage config. */
public record StageConfigEnvironment(
        Map<String, String> variables, Map<String, String> secretRefs, Map<String, String> environment) {}
