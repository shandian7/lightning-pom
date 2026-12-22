package com.lightningpom.ai.controlplane.ai;

/** One complete OpenAI-compatible function call. Arguments remain the model's raw JSON text. */
public record AiToolCall(String id, String name, String arguments) {}
