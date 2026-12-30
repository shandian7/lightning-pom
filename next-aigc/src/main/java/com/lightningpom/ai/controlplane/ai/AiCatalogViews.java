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

import com.lightningpom.ai.controlplane.ai.AiCatalogService.ProviderView;
import com.lightningpom.core.ai.AiCatalogException;
import com.lightningpom.core.ai.AiCatalogStore;
import com.lightningpom.core.ai.AiCatalogStore.Credential;
import com.lightningpom.core.ai.AiCatalogStore.Model;
import com.lightningpom.core.ai.AiCatalogStore.Preference;
import com.lightningpom.core.ai.AiCatalogStore.Provider;
import com.lightningpom.core.security.Principal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Tenant-merged provider and model view assembly extracted from {@link AiCatalogService}. */
final class AiCatalogViews {

    private final AiCatalogStore store;
    private final AiProperties properties;

    AiCatalogViews(AiCatalogStore store, AiProperties properties) {
        this.store = store;
        this.properties = properties;
    }

    List<ProviderView> providers(Principal caller, boolean platformAdmin) {
        // Only the platform administrator maintains the catalogue and therefore needs to see disabled
        // providers. A tenant manager still reads the catalog through the enabled-only view; otherwise an
        // OWNER would see a provider the product has already withdrawn from every tenant.
        Map<UUID, Boolean> credentials = new HashMap<>();
        for (Credential credential : store.listCredentials(caller.tenant())) {
            credentials.put(credential.providerId(), true);
        }
        Map<UUID, Integer> selected = new HashMap<>();
        Map<UUID, UUID> providerByModel = new HashMap<>();
        for (Model model : store.listModels(null, null)) {
            providerByModel.put(model.id(), model.providerId());
        }
        for (Preference preference : store.listPreferences(caller.tenant())) {
            if (preference.enabled()) {
                UUID providerId = providerByModel.get(preference.modelId());
                if (providerId != null) {
                    selected.merge(providerId, 1, Integer::sum);
                }
            }
        }
        return store.listProviders().stream()
                .filter(provider -> platformAdmin || provider.enabled())
                .sorted(Comparator.comparingInt(Provider::sortOrder).thenComparing(Provider::providerCode))
                .map(provider -> new ProviderView(
                        provider.id(),
                        provider.providerCode(),
                        provider.name(),
                        provider.logoKey(),
                        provider.baseUrl(),
                        provider.capabilities(),
                        provider.sortOrder(),
                        provider.enabled(),
                        credentials.containsKey(provider.id()),
                        selected.getOrDefault(provider.id(), 0),
                        provider.createdAt().toEpochMilli(),
                        provider.updatedAt().toEpochMilli()))
                .toList();
    }

    ProviderView providerView(Principal caller, Provider provider) {
        boolean hasCredential =
                store.findCredential(caller.tenant(), provider.id()).isPresent();
        int selected = 0;
        Map<UUID, UUID> models = new HashMap<>();
        for (Model model : store.listModels(provider.id(), null)) {
            models.put(model.id(), provider.id());
        }
        for (Preference preference : store.listPreferences(caller.tenant())) {
            if (preference.enabled() && models.containsKey(preference.modelId())) {
                selected++;
            }
        }
        return providerView(provider, hasCredential, selected);
    }

    private static ProviderView providerView(Provider provider, boolean hasCredential, int selected) {
        return new ProviderView(
                provider.id(),
                provider.providerCode(),
                provider.name(),
                provider.logoKey(),
                provider.baseUrl(),
                provider.capabilities(),
                provider.sortOrder(),
                provider.enabled(),
                hasCredential,
                selected,
                provider.createdAt().toEpochMilli(),
                provider.updatedAt().toEpochMilli());
    }

    List<ModelView> models(Principal caller, UUID providerId, String type, boolean platformAdmin, boolean manager) {
        Map<UUID, Preference> preferences = indexPreferences(caller);
        Map<UUID, Boolean> credentials = indexCredentials(caller);
        Map<UUID, Provider> providers = indexProviders();
        List<ModelView> out = new ArrayList<>();
        for (Model model : store.listModels(providerId, AiCatalogValidation.normalizeType(type))) {
            Provider provider = providers.get(model.providerId());
            if (provider == null) {
                continue;
            }
            Preference preference = preferences.get(model.id());
            boolean hasKey = credentials.containsKey(provider.id());
            boolean tenantEnabled = preference != null && preference.enabled();
            boolean usable = isUsable(model, provider, preference, hasKey);
            if (!selectable(model, provider, usable, platformAdmin, manager)) {
                continue;
            }
            out.add(modelView(model, provider, preference, hasKey, tenantEnabled, usable));
        }
        out.sort(orderedBy(providers));
        return List.copyOf(out);
    }

    private Map<UUID, Preference> indexPreferences(Principal caller) {
        Map<UUID, Preference> preferences = new HashMap<>();
        for (Preference preference : store.listPreferences(caller.tenant())) {
            preferences.put(preference.modelId(), preference);
        }
        return preferences;
    }

    private Map<UUID, Boolean> indexCredentials(Principal caller) {
        Map<UUID, Boolean> credentials = new HashMap<>();
        for (Credential credential : store.listCredentials(caller.tenant())) {
            credentials.put(credential.providerId(), true);
        }
        return credentials;
    }

    private Map<UUID, Provider> indexProviders() {
        Map<UUID, Provider> providers = new HashMap<>();
        for (Provider provider : store.listProviders()) {
            providers.put(provider.id(), provider);
        }
        return providers;
    }

    private static boolean selectable(
            Model model, Provider provider, boolean usable, boolean platformAdmin, boolean manager) {
        if (!platformAdmin && (!provider.enabled() || !model.enabled())) {
            return false;
        }
        return manager || usable && "CHAT".equals(model.modelType());
    }

    private static Comparator<ModelView> orderedBy(Map<UUID, Provider> providers) {
        return Comparator.comparingInt((ModelView view) -> providerSortOrder(providers, view.providerId()))
                .thenComparingInt(ModelView::sortOrder)
                .thenComparing(ModelView::modelName);
    }

    private static int providerSortOrder(Map<UUID, Provider> providers, UUID providerId) {
        Provider provider = providers.get(providerId);
        return provider == null ? Integer.MAX_VALUE : provider.sortOrder();
    }

    ModelView modelView(Principal caller, Model model) {
        Provider provider =
                store.findProvider(model.providerId()).orElseThrow(() -> new AiCatalogException("no such AI provider"));
        Preference preference =
                store.findPreference(caller.tenant(), model.id()).orElse(null);
        boolean hasCredential =
                store.findCredential(caller.tenant(), provider.id()).isPresent();
        boolean tenantEnabled = preference != null && preference.enabled();
        boolean usable = isUsable(model, provider, preference, hasCredential);
        return modelView(model, provider, preference, hasCredential, tenantEnabled, usable);
    }

    private boolean isUsable(Model model, Provider provider, Preference preference, boolean hasKey) {
        return model.enabled()
                && provider.enabled()
                && preference != null
                && preference.enabled()
                && hasKey
                && properties.isValidBaseUrl(provider.baseUrl());
    }

    private static ModelView modelView(
            Model model,
            Provider provider,
            Preference preference,
            boolean hasKey,
            boolean tenantEnabled,
            boolean usable) {
        return new ModelView(
                model.id(),
                provider.id(),
                provider.providerCode(),
                provider.name(),
                provider.enabled(),
                model.modelType(),
                model.modelName(),
                model.displayName(),
                model.defaultParams(),
                model.extData(),
                model.sortOrder(),
                model.enabled(),
                tenantEnabled,
                preference != null && preference.defaultModel(),
                preference == null ? Map.of() : preference.paramsOverride(),
                hasKey,
                usable);
    }
}
