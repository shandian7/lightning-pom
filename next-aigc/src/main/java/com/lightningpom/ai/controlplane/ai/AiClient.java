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
import java.util.function.Consumer;

/** The outbound model hop. Every implementation must stream deltas before returning the full answer. */
public interface AiClient {

    /**
     * Calls one OpenAI-compatible {@code /chat/completions} endpoint and returns the concatenated answer.
     *
     * @param delta receives each text fragment as it arrives, in order; never the key or any metadata
     */
    String complete(
            String baseUrl,
            String apiKey,
            String model,
            List<AiChatMessage> messages,
            boolean structured,
            Consumer<String> delta);

    /**
     * One streamed completion that may request function calls. Implementations that do not support tools refuse
     * explicitly; callers must not silently fall back to a text-only request and expose tools that cannot run.
     */
    default AiToolCompletion completeWithTools(
            String baseUrl,
            String apiKey,
            String model,
            List<AiToolMessage> messages,
            List<AiToolDefinition> tools,
            Consumer<String> delta,
            AiStreamControl control) {
        throw new UnsupportedOperationException("tool calling is not supported by this AI client");
    }

    /** One minimal embedding request for a provider connectivity check. */
    default void probeEmbedding(String baseUrl, String apiKey, String model) {
        throw new UnsupportedOperationException("embedding probe is not supported");
    }

    /** Source-compatible single-prompt helper for existing callers and tests. */
    default String complete(
            String baseUrl, String apiKey, String model, String prompt, boolean structured, Consumer<String> delta) {
        return complete(baseUrl, apiKey, model, List.of(new AiChatMessage("user", prompt)), structured, delta);
    }
}
