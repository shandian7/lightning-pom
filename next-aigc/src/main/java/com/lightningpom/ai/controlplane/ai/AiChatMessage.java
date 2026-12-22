package com.lightningpom.ai.controlplane.ai;

/** One chat message in the order the model should consume it. */
public record AiChatMessage(String role, String content) {}
