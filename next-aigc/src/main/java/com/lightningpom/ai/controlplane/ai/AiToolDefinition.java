package com.lightningpom.ai.controlplane.ai;

import java.util.Map;

/** A function exposed to the model. Parameters are already projected to the supported JSON Schema subset. */
public record AiToolDefinition(String name, String description, Map<String, Object> parameters) {}
