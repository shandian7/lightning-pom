package com.lightningpom.ai.controlplane.ai;

import java.util.List;

/** The concatenated text and complete function calls from one streamed model completion. */
public record AiToolCompletion(String content, List<AiToolCall> toolCalls) {

    public AiToolCompletion {
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
    }
}
