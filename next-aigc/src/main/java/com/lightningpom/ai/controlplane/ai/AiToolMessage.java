package com.lightningpom.ai.controlplane.ai;

import java.util.List;

/**
 * One message in a tool-aware model conversation.
 *
 * <p>{@code toolCalls} is present only on an assistant message that requested functions; {@code toolCallId}
 * is present only on a {@code tool} message carrying one call's observation.
 */
public record AiToolMessage(String role, String content, List<AiToolCall> toolCalls, String toolCallId) {

    public AiToolMessage {
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
    }

    public static AiToolMessage plain(String role, String content) {
        return new AiToolMessage(role, content, List.of(), null);
    }

    public static AiToolMessage assistantWithCalls(String content, List<AiToolCall> calls) {
        return new AiToolMessage("assistant", content, calls, null);
    }

    public static AiToolMessage toolResult(String toolCallId, String content) {
        return new AiToolMessage("tool", content, List.of(), toolCallId);
    }
}
