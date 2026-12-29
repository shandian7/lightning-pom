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
package com.lightningpom.ai.controlplane.controller;

import com.lightningpom.ai.controlplane.ai.AiChatMessage;
import com.lightningpom.core.ai.AiCatalogStore.Model;
import com.lightningpom.core.ai.AiCatalogStore.Provider;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Request/response records for the AI endpoints, kept out of the controller so it stays a router. */
record AiConfigView(
        String source,
        UUID modelId,
        UUID providerId,
        String providerName,
        String model,
        String displayName,
        String baseUrl,
        String apiKeyMasked,
        boolean tenantOverride,
        boolean legacyVariablesPresent,
        boolean chatAvailable,
        boolean embeddingAvailable) {}

record AiProviderBody(
        String providerCode,
        String name,
        String logoKey,
        String baseUrl,
        List<String> capabilities,
        Integer sortOrder,
        Boolean enabled) {}

record AiModelBody(
        String providerId,
        String modelType,
        String modelName,
        String displayName,
        Map<String, Object> defaultParams,
        Map<String, Object> extData,
        Integer sortOrder,
        Boolean enabled) {}

record AiCredentialBody(String apiKey) {}

record AiPreferenceBody(Boolean enabled, Boolean isDefault, Map<String, Object> paramsOverride) {}

record AiSortBody(List<String> ids, String providerId) {}

record AiMessageInput(String role, String content) {}

record AiChatRequest(
        String prompt,
        List<AiMessageInput> messages,
        String modelId,
        Boolean structured,
        List<UUID> mcpServerIds,
        List<UUID> datasetIds,
        Boolean kbSearch) {

    public AiChatRequest(
            String prompt, List<AiMessageInput> messages, String modelId, Boolean structured, List<UUID> mcpServerIds) {
        this(prompt, messages, modelId, structured, mcpServerIds, List.of(), Boolean.FALSE);
    }
}

/** Request-body validation and conversion shared by the AI endpoints. */
final class AiRequestParsing {

    static final int MAX_PROMPT_CHARS = 8_000;
    static final int MAX_MESSAGES = 40;
    static final int MAX_TOTAL_CHARS = 32_000;

    private AiRequestParsing() {}

    static List<AiChatMessage> messages(AiChatRequest body) {
        if (body == null) {
            throw new IllegalArgumentException("a chat request is required");
        }
        List<AiChatMessage> out = new ArrayList<>();
        appendMessages(body.messages(), out);
        appendPrompt(body.prompt(), out);
        if (out.isEmpty() || out.stream().noneMatch(message -> "user".equals(message.role()))) {
            throw new IllegalArgumentException("at least one user message is required");
        }
        return List.copyOf(out);
    }

    private static void appendMessages(List<AiMessageInput> messages, List<AiChatMessage> out) {
        if (messages == null) {
            return;
        }
        if (messages.size() > MAX_MESSAGES) {
            throw new IllegalArgumentException("at most 40 messages are allowed");
        }
        int total = 0;
        for (AiMessageInput message : messages) {
            validateMessage(message);
            if (message.content().length() > MAX_PROMPT_CHARS) {
                throw new IllegalArgumentException("each message is at most 8000 characters");
            }
            total += message.content().length();
            if (total > MAX_TOTAL_CHARS) {
                throw new IllegalArgumentException("messages total at most 32000 characters");
            }
            out.add(new AiChatMessage(message.role(), message.content()));
        }
    }

    private static void validateMessage(AiMessageInput message) {
        if (message == null
                || message.role() == null
                || message.content() == null
                || !List.of("user", "assistant", "system").contains(message.role())) {
            throw new IllegalArgumentException("each message needs role user/assistant/system and content");
        }
    }

    private static void appendPrompt(String prompt, List<AiChatMessage> out) {
        if (prompt == null || prompt.isBlank()) {
            return;
        }
        if (prompt.length() > MAX_PROMPT_CHARS) {
            throw new IllegalArgumentException("a prompt is at most 8000 characters");
        }
        out.add(new AiChatMessage("user", prompt));
    }

    static Provider provider(AiProviderBody body, UUID id) {
        if (body == null) {
            throw new IllegalArgumentException("a provider body is required");
        }
        return new Provider(
                id,
                body.providerCode(),
                body.name(),
                body.logoKey(),
                body.baseUrl(),
                body.capabilities(),
                body.sortOrder() == null ? 0 : body.sortOrder(),
                body.enabled() == null || body.enabled(),
                Instant.EPOCH,
                Instant.EPOCH);
    }

    static Model model(AiModelBody body) {
        if (body == null) {
            throw new IllegalArgumentException("a model body is required");
        }
        if (body.providerId() == null || body.providerId().isBlank()) {
            throw new IllegalArgumentException("providerId is required");
        }
        return new Model(
                null,
                uuid(body.providerId()),
                body.modelType(),
                body.modelName(),
                body.displayName(),
                Map.of(),
                // Reasoning parameters stay out in P0, but capability flags (toolCalling) must survive:
                // resolveToolChat reads model.extData() and the console writes exactly this field.
                body.extData() == null ? Map.of() : Map.copyOf(body.extData()),
                body.sortOrder() == null ? 0 : body.sortOrder(),
                body.enabled() == null || body.enabled(),
                Instant.EPOCH,
                Instant.EPOCH);
    }

    static List<UUID> ids(AiSortBody body) {
        if (body == null || body.ids() == null) {
            throw new IllegalArgumentException("ids are required");
        }
        return body.ids().stream().map(AiRequestParsing::uuid).toList();
    }

    static UUID uuid(String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException("invalid UUID: " + value, failure);
        }
    }

    static String mask(String key) {
        return key == null || key.length() <= 4 ? "****" : "****" + key.substring(key.length() - 4);
    }
}
