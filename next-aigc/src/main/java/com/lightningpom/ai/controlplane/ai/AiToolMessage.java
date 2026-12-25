/*
 * Copyright 2026 LightningPom contributors
 * SPDX-License-Identifier: Apache-2.0
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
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
