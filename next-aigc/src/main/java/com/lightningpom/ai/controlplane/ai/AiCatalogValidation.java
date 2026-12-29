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

import com.lightningpom.core.ai.AiCatalogException;
import com.lightningpom.core.ai.AiCatalogStore;
import com.lightningpom.core.ai.AiCatalogStore.Model;
import com.lightningpom.core.ai.AiCatalogStore.Provider;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/** Provider, model, type and ordering validation extracted from {@link AiCatalogService}. */
final class AiCatalogValidation {

    private static final Set<String> TYPES = Set.of("CHAT", "EMBEDDING");
    private static final Set<String> CAPABILITIES = TYPES;

    private final AiCatalogStore store;
    private final AiProperties properties;

    AiCatalogValidation(AiCatalogStore store, AiProperties properties) {
        this.store = store;
        this.properties = properties;
    }

    void validateProvider(Provider input, boolean create) {
        if (input == null) {
            throw new IllegalArgumentException("a provider body is required");
        }
        requireProviderCode(input.providerCode());
        requireBoundedText(input.name(), 128, "provider name is required and at most 128 characters");
        if (input.logoKey() != null && input.logoKey().length() > 200) {
            throw new IllegalArgumentException("logoKey is at most 200 characters");
        }
        requireBaseUrl(input.baseUrl());
        requireCapabilities(input.capabilities());
        if (create && input.id() != null) {
            throw new IllegalArgumentException("provider id is assigned by the server");
        }
    }

    void validateModel(Model input) {
        if (input == null || input.providerId() == null) {
            throw new IllegalArgumentException("providerId is required");
        }
        Provider provider = requireProvider(input.providerId());
        if (!TYPES.contains(input.modelType())) {
            throw new IllegalArgumentException("modelType must be CHAT or EMBEDDING");
        }
        if (!provider.capabilities().contains(input.modelType())) {
            throw new IllegalArgumentException("the provider does not declare capability " + input.modelType());
        }
        requireBoundedText(input.modelName(), 200, "modelName is required and at most 200 characters");
        requireBoundedText(input.displayName(), 200, "displayName is required and at most 200 characters");
    }

    private static void requireProviderCode(String code) {
        if (code == null || !code.matches("[a-z0-9][a-z0-9_-]{0,63}")) {
            throw new IllegalArgumentException("providerCode must be 1-64 lowercase letters, digits, _ or -");
        }
    }

    private static void requireBoundedText(String value, int max, String message) {
        if (value == null || value.isBlank() || value.length() > max) {
            throw new IllegalArgumentException(message);
        }
    }

    private void requireBaseUrl(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank() || baseUrl.length() > 500) {
            throw new IllegalArgumentException("baseUrl is required and at most 500 characters");
        }
        if (!properties.isValidBaseUrl(baseUrl)) {
            throw new IllegalArgumentException("baseUrl must be an absolute URI with a host");
        }
    }

    private static void requireCapabilities(List<String> capabilities) {
        if (capabilities == null
                || capabilities.isEmpty()
                || !CAPABILITIES.containsAll(capabilities)
                || new HashSet<>(capabilities).size() != capabilities.size()) {
            throw new IllegalArgumentException("capabilities must be a non-empty unique subset of CHAT, EMBEDDING");
        }
    }

    Provider requireProvider(UUID id) {
        return store.findProvider(id).orElseThrow(() -> new AiCatalogException("no such AI provider"));
    }

    static String normalizeType(String type) {
        if (type == null || type.isBlank()) {
            return null;
        }
        String normalized = type.trim().toUpperCase(Locale.ROOT);
        if (!TYPES.contains(normalized)) {
            throw new IllegalArgumentException("type must be CHAT or EMBEDDING");
        }
        return normalized;
    }

    static void validateIds(List<UUID> ids, List<UUID> all, String family) {
        if (ids == null
                || ids.size() != all.size()
                || new HashSet<>(ids).size() != ids.size()
                || !new HashSet<>(ids).equals(new HashSet<>(all))) {
            throw new IllegalArgumentException("ids must contain every " + family + " exactly once");
        }
    }
}
