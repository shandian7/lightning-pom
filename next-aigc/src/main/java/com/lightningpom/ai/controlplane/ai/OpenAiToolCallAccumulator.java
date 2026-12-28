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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Accumulates OpenAI streamed tool-call fragments by their stable delta index. */
final class OpenAiToolCallAccumulator {

    private final TreeMap<Integer, Builder> calls = new TreeMap<>();

    void accept(List<?> fragments) {
        if (fragments == null) {
            return;
        }
        for (int position = 0; position < fragments.size(); position++) {
            if (!(fragments.get(position) instanceof Map<?, ?> fragment)) {
                throw new IllegalStateException("model tool_calls contains a non-object fragment");
            }
            int index = index(fragment.get("index"), position);
            Builder builder = calls.computeIfAbsent(index, ignored -> new Builder());
            builder.merge(fragment);
        }
    }

    List<AiToolCall> complete() {
        List<AiToolCall> out = new ArrayList<>();
        for (Builder builder : calls.values()) {
            if (builder.id == null || builder.id.isBlank() || builder.name == null || builder.name.isBlank()) {
                throw new IllegalStateException("model returned an incomplete tool call");
            }
            String arguments = builder.arguments.isEmpty() ? "{}" : builder.arguments.toString();
            out.add(new AiToolCall(builder.id, builder.name, arguments));
        }
        return List.copyOf(out);
    }

    private static int index(Object value, int fallback) {
        if (value == null) {
            return fallback;
        }
        if (value instanceof Number number) {
            int index = number.intValue();
            if (index < 0) {
                throw new IllegalStateException("model returned a negative tool-call index");
            }
            return index;
        }
        try {
            int index = Integer.parseInt(value.toString());
            if (index < 0) {
                throw new NumberFormatException("negative");
            }
            return index;
        } catch (NumberFormatException failure) {
            throw new IllegalStateException("model returned an invalid tool-call index", failure);
        }
    }

    private static final class Builder {
        private String id;
        private String name;
        private final StringBuilder arguments = new StringBuilder();

        void merge(Map<?, ?> fragment) {
            mergeId(fragment.get("id"));
            if (fragment.get("function") instanceof Map<?, ?> function) {
                mergeName(function.get("name"));
                mergeArguments(function.get("arguments"));
            }
        }

        private void mergeId(Object fragmentId) {
            if (fragmentId instanceof String text && !text.isBlank()) {
                if (id != null && !id.equals(text)) {
                    throw new IllegalStateException("model changed a tool-call id between fragments");
                }
                id = text;
            }
        }

        private void mergeName(Object fragmentName) {
            if (fragmentName instanceof String text && !text.isBlank()) {
                if (name != null && !name.equals(text)) {
                    throw new IllegalStateException("model changed a tool name between fragments");
                }
                name = text;
            }
        }

        private void mergeArguments(Object fragmentArguments) {
            if (fragmentArguments instanceof String text) {
                arguments.append(text);
            } else if (fragmentArguments != null) {
                throw new IllegalStateException("model tool-call arguments must be streamed as strings");
            }
        }
    }
}
