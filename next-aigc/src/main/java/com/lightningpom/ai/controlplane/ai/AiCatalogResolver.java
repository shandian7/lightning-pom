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

import com.lightningpom.ai.core.ai.AiProviderKeyCipher;
import com.lightningpom.core.ai.AiCatalogStore;
import com.lightningpom.core.ai.AiCatalogStore.Model;
import com.lightningpom.core.ai.AiCatalogStore.Preference;
import com.lightningpom.core.ai.AiCatalogStore.Provider;
import com.lightningpom.core.variable.TenantVariableResolver;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

/** Catalog, credential and legacy-variable resolution for {@link AiService}. */
final class AiCatalogResolver {

    private final AiProperties properties;
    private final TenantVariableResolver variables;
    private final AiCatalogStore catalog;
    private final AiProviderKeyCipher cipher;

    AiCatalogResolver(
            AiProperties properties,
            TenantVariableResolver variables,
            AiCatalogStore catalog,
            AiProviderKeyCipher cipher) {
        this.properties = properties;
        this.variables = variables;
        this.catalog = catalog;
        this.cipher = cipher;
    }

    Optional<AiService.EffectiveConfig> resolveForTenant(
            com.lightningpom.core.TenantId tenant, boolean requireKey, String modelId, String type) {
        Map<String, String> values = variables.values(tenant);
        if (catalog == null || cipher == null) {
            if (modelId != null && !modelId.isBlank()) {
                throw new com.lightningpom.core.ai.AiCatalogException("the selected AI model is unavailable");
            }
            return legacyConfig(values, requireKey, type);
        }
        Optional<AiService.EffectiveConfig> selected = resolveCatalog(tenant, requireKey, modelId, type);
        return selected.isPresent() ? selected : legacyConfig(values, requireKey, type);
    }

    private Optional<AiService.EffectiveConfig> resolveCatalog(
            com.lightningpom.core.TenantId tenant, boolean requireKey, String modelId, String type) {
        Map<UUID, String> keys = credentialKeys(tenant);
        List<CatalogCandidate> candidates =
                usableCatalogModels(tenant, type, keys, requireKey).toList();
        if (modelId != null && !modelId.isBlank()) {
            UUID id = UUID.fromString(modelId);
            CatalogCandidate selected = candidates.stream()
                    .filter(candidate -> candidate.model().id().equals(id))
                    .findFirst()
                    .orElseThrow(() -> new com.lightningpom.core.ai.AiCatalogException(
                            "the selected AI model is not enabled for this tenant"));
            return Optional.of(selected.effective());
        }
        return candidates.isEmpty()
                ? Optional.empty()
                : Optional.of(candidates.getFirst().effective());
    }

    // Only the tenant's own sealed variables feed this branch now; without them (and without a
    // catalogue row above) there is no model to call - source NONE, and the console points the
    // operator at Model settings instead of silently using some deployment default.
    private static Optional<AiService.EffectiveConfig> legacyConfig(
            Map<String, String> values, boolean requireKey, String type) {
        String model = "EMBEDDING".equals(type)
                ? values.get(AiProperties.EMBEDDING_MODEL_VARIABLE)
                : values.get(AiProperties.MODEL_VARIABLE);
        String baseUrl = values.get(AiProperties.BASE_URL_VARIABLE);
        String key = values.get(AiProperties.API_KEY_VARIABLE);
        if (model == null || model.isBlank() || baseUrl == null || baseUrl.isBlank()) {
            return Optional.empty();
        }
        if (requireKey && (key == null || key.isBlank())) {
            return Optional.empty();
        }
        return Optional.of(
                new AiService.EffectiveConfig(model, baseUrl, key, true, "LEGACY", null, null, null, null, type));
    }

    private record CatalogCandidate(Provider provider, Model model, String key, Preference preference) {
        AiService.EffectiveConfig effective() {
            return new AiService.EffectiveConfig(
                    model.modelName(),
                    provider.baseUrl(),
                    key,
                    true,
                    "PROVIDER",
                    model.id(),
                    provider.id(),
                    provider.name(),
                    model.displayName(),
                    model.modelType());
        }
    }

    private Stream<CatalogCandidate> usableCatalogModels(
            com.lightningpom.core.TenantId tenant, String type, Map<UUID, String> keys, boolean requireKey) {
        Map<UUID, Preference> preferences = new HashMap<>();
        for (Preference preference : catalog.listPreferences(tenant)) {
            preferences.put(preference.modelId(), preference);
        }
        Map<UUID, Provider> providers = new HashMap<>();
        for (Provider provider : catalog.listProviders()) {
            providers.put(provider.id(), provider);
        }
        return catalog.listModels(null, type).stream()
                .filter(Model::enabled)
                .filter(model -> {
                    Provider provider = providers.get(model.providerId());
                    return provider != null && provider.enabled() && properties.isValidBaseUrl(provider.baseUrl());
                })
                .filter(model -> {
                    Preference preference = preferences.get(model.id());
                    return preference != null && preference.enabled();
                })
                .filter(model -> !requireKey || keys.containsKey(model.providerId()))
                .map(model -> new CatalogCandidate(
                        providers.get(model.providerId()),
                        model,
                        keys.get(model.providerId()),
                        preferences.get(model.id())))
                .sorted(Comparator.comparing((CatalogCandidate candidate) ->
                                !candidate.preference().defaultModel())
                        .thenComparingInt(candidate -> candidate.model().sortOrder())
                        .thenComparing(candidate -> candidate.model().modelName()));
    }

    private Map<UUID, String> credentialKeys(com.lightningpom.core.TenantId tenant) {
        Map<UUID, String> keys = new HashMap<>();
        for (AiCatalogStore.Credential credential : catalog.listCredentials(tenant)) {
            try {
                keys.put(credential.providerId(), cipher.open(credential.sealed()));
            } catch (RuntimeException bestEffortFailure) {
                // swallow: an unreadable envelope behaves like a missing key; it never becomes an API response

                System.getLogger(AiService.class.getName())
                        .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
            }
        }
        return keys;
    }
}
