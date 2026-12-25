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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.ai.AiCatalogStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Small tenant-aware fake for resolver and preference tests. */
final class InMemoryAiCatalogStore implements AiCatalogStore {
    final List<Provider> providers = new ArrayList<>();
    final List<Model> models = new ArrayList<>();
    final List<Credential> credentials = new ArrayList<>();
    final List<Preference> preferences = new ArrayList<>();

    @Override
    public List<Provider> listProviders() {
        return List.copyOf(providers);
    }

    @Override
    public Optional<Provider> findProvider(UUID id) {
        return providers.stream().filter(row -> row.id().equals(id)).findFirst();
    }

    @Override
    public void createProvider(Provider provider) {
        providers.add(provider);
    }

    @Override
    public void updateProvider(Provider provider) {
        replace(providers, provider, Provider::id);
    }

    @Override
    public int countProviderModels(UUID providerId) {
        return (int) models.stream()
                .filter(row -> row.providerId().equals(providerId))
                .count();
    }

    @Override
    public int countProviderCredentials(UUID providerId) {
        return (int) credentials.stream()
                .filter(row -> row.providerId().equals(providerId))
                .count();
    }

    @Override
    public boolean deleteProvider(UUID id) {
        return providers.removeIf(row -> row.id().equals(id));
    }

    @Override
    public void updateProviderSort(List<UUID> ids) {}

    @Override
    public List<Model> listModels(UUID providerId, String modelType) {
        return models.stream()
                .filter(row -> providerId == null || row.providerId().equals(providerId))
                .filter(row -> modelType == null || row.modelType().equals(modelType))
                .toList();
    }

    @Override
    public Optional<Model> findModel(UUID id) {
        return models.stream().filter(row -> row.id().equals(id)).findFirst();
    }

    @Override
    public void createModel(Model model) {
        models.add(model);
    }

    @Override
    public void updateModel(Model model) {
        replace(models, model, Model::id);
    }

    @Override
    public int countModelPreferences(UUID modelId) {
        return (int) preferences.stream()
                .filter(row -> row.modelId().equals(modelId))
                .count();
    }

    @Override
    public boolean deleteModel(UUID id) {
        return models.removeIf(row -> row.id().equals(id));
    }

    @Override
    public void updateModelSort(List<UUID> ids) {}

    @Override
    public List<Credential> listCredentials(TenantId tenant) {
        return credentials.stream().filter(row -> row.tenant().equals(tenant)).toList();
    }

    @Override
    public Optional<Credential> findCredential(TenantId tenant, UUID providerId) {
        return credentials.stream()
                .filter(row -> row.tenant().equals(tenant) && row.providerId().equals(providerId))
                .findFirst();
    }

    @Override
    public void saveCredential(Credential credential) {
        credentials.removeIf(row ->
                row.tenant().equals(credential.tenant()) && row.providerId().equals(credential.providerId()));
        credentials.add(credential);
    }

    @Override
    public boolean deleteCredential(TenantId tenant, UUID providerId) {
        return credentials.removeIf(
                row -> row.tenant().equals(tenant) && row.providerId().equals(providerId));
    }

    @Override
    public List<Preference> listPreferences(TenantId tenant) {
        return preferences.stream().filter(row -> row.tenant().equals(tenant)).toList();
    }

    @Override
    public Optional<Preference> findPreference(TenantId tenant, UUID modelId) {
        return preferences.stream()
                .filter(row -> row.tenant().equals(tenant) && row.modelId().equals(modelId))
                .findFirst();
    }

    @Override
    public void clearDefaults(TenantId tenant, String modelType) {
        for (int i = 0; i < preferences.size(); i++) {
            Preference row = preferences.get(i);
            if (row.tenant().equals(tenant) && modelType.equals(row.defaultType()) && row.defaultModel()) {
                preferences.set(
                        i,
                        new Preference(
                                row.tenant(),
                                row.modelId(),
                                row.enabled(),
                                false,
                                null,
                                row.paramsOverride(),
                                row.updatedAt()));
            }
        }
    }

    @Override
    public void clearModelDefault(UUID modelId) {
        for (int i = 0; i < preferences.size(); i++) {
            Preference row = preferences.get(i);
            if (row.modelId().equals(modelId)) {
                preferences.set(i, disabled(row));
            }
        }
    }

    @Override
    public void clearProviderDefaults(UUID providerId) {
        for (Model model : models) {
            if (model.providerId().equals(providerId)) {
                clearModelDefault(model.id());
            }
        }
    }

    private static Preference disabled(Preference row) {
        return new Preference(row.tenant(), row.modelId(), false, false, null, row.paramsOverride(), row.updatedAt());
    }

    @Override
    public void savePreference(Preference preference) {
        preferences.removeIf(
                row -> row.tenant().equals(preference.tenant()) && row.modelId().equals(preference.modelId()));
        preferences.add(preference);
    }

    private static <T> void replace(List<T> rows, T replacement, java.util.function.Function<T, UUID> id) {
        for (int i = 0; i < rows.size(); i++) {
            if (id.apply(rows.get(i)).equals(id.apply(replacement))) {
                rows.set(i, replacement);
                return;
            }
        }
        rows.add(replacement);
    }
}
