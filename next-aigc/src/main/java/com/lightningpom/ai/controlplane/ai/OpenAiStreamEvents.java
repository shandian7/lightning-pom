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
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads one server-sent event line from an OpenAI-compatible chat stream.
 *
 * <p>Both the plain completion and the tool-calling path end at the same {@code data:} / {@code [DONE]} rules
 * and both skip events that carry no delta rather than aborting a completion halfway through. Keeping the
 * shape in one place stops the two parsers from drifting apart.
 */
final class OpenAiStreamEvents {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private OpenAiStreamEvents() {}

    /** The delta fragment carried by one SSE line, or null when the line holds no usable delta. */
    static Map<?, ?> deltaOf(String line) {
        String data = line.startsWith("data:") ? line.substring(5).trim() : "";
        if (data.isEmpty() || data.equals("[DONE]")) {
            return null;
        }
        Map<?, ?> event = JSON.readValue(data, Map.class);
        if (!(event.get("choices") instanceof List<?> choices)
                || choices.isEmpty()
                || !(choices.getFirst() instanceof Map<?, ?> choice)) {
            return null;
        }
        return choice.get("delta") instanceof Map<?, ?> delta ? delta : null;
    }
}
