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
import com.lightningpom.core.ai.AiCatalogException;
import com.lightningpom.core.ai.AiCatalogStore;
import com.lightningpom.core.ai.AiCatalogStore.Credential;
import com.lightningpom.core.ai.AiCatalogStore.Model;
import com.lightningpom.core.ai.AiCatalogStore.Preference;
import com.lightningpom.core.ai.AiCatalogStore.Provider;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.variable.TenantVariableResolver;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Authorization, validation, audit and tenant-merged views for the AI catalog. */
public final class AiCatalogService {

    public static final String PROVIDER_CREATE = "ai.provider.create";
    public static final String PROVIDER_UPDATE = "ai.provider.update";
    public static final String PROVIDER_DELETE = "ai.provider.delete";
    public static final String MODEL_CREATE = "ai.model.create";
    public static final String MODEL_UPDATE = "ai.model.update";
    public static final String MODEL_DELETE = "ai.model.delete";
    public static final String CREDENTIAL_PUT = "ai.credential.put";
    public static final String CREDENTIAL_DELETE = "ai.credential.delete";
    public static final String MODEL_PREFERENCE = "ai.model.preference";

    private final AiCatalogStore store;
    private final AiProviderKeyCipher cipher;
    private final AiCatalogViews views;
    private final AiCatalogValidation validation;
    private final AuditRecorder audit;
    private final UnitOfWork unitOfWork;
    private final Clock clock;

    public AiCatalogService(
            AiCatalogStore store,
            AiProviderKeyCipher cipher,
            AiProperties properties,
            TenantVariableResolver variables,
            AuditRecorder audit,
            UnitOfWork unitOfWork,
            Clock clock) {
        this.store = store;
        this.cipher = cipher;
        this.views = new AiCatalogViews(store, properties);
        this.validation = new AiCatalogValidation(store, properties);
        this.audit = audit;
        this.unitOfWork = unitOfWork;
        this.clock = clock;
    }

    public record ProviderView(
            UUID id,
            String providerCode,
            String name,
            String logoKey,
            String baseUrl,
            List<String> capabilities,
            int sortOrder,
            boolean enabled,
            boolean hasCredential,
            int selectedModelCount,
            long createdAtEpochMillis,
            long updatedAtEpochMillis) {}

    public List<ProviderView> providers(Principal caller) {
        requireRead(caller);
        return views.providers(caller, isPlatformAdmin());
    }

    public ProviderView providerView(Principal caller, Provider provider) {
        return views.providerView(caller, provider);
    }

    public Provider createProvider(Principal caller, Provider input) {
        requirePlatformAdmin(caller);
        validation.validateProvider(input, true);
        Instant now = clock.instant();
        Provider provider = new Provider(
                UUID.randomUUID(),
                input.providerCode(),
                input.name(),
                input.logoKey(),
                input.baseUrl(),
                input.capabilities(),
                input.sortOrder(),
                input.enabled(),
                now,
                now);
        store.createProvider(provider);
        audit(
                caller,
                PROVIDER_CREATE,
                AuditTargets.AI_PROVIDER + provider.id(),
                AuditDetails.of("providerId", provider.id(), "provider", provider.providerCode()));
        return provider;
    }

    public Provider updateProvider(Principal caller, UUID id, Provider input) {
        requirePlatformAdmin(caller);
        Provider previous = store.findProvider(id).orElseThrow(() -> new AiCatalogException("no such AI provider"));
        validation.validateProvider(input, false);
        for (String capability : previous.capabilities()) {
            if (!input.capabilities().contains(capability)
                    && !store.listModels(id, capability).isEmpty()) {
                throw new IllegalArgumentException(
                        "cannot remove " + capability + " while models of that type still exist");
            }
        }
        Provider provider = new Provider(
                id,
                input.providerCode(),
                input.name(),
                input.logoKey(),
                input.baseUrl(),
                input.capabilities(),
                input.sortOrder(),
                input.enabled(),
                previous.createdAt(),
                clock.instant());
        unitOfWork.run(() -> {
            store.updateProvider(provider);
            if (!provider.enabled()) {
                store.clearProviderDefaults(id);
            }
        });
        audit(
                caller,
                PROVIDER_UPDATE,
                AuditTargets.AI_PROVIDER + id,
                AuditDetails.of("providerId", id, "enabled", provider.enabled()));
        return provider;
    }

    public void deleteProvider(Principal caller, UUID id) {
        requirePlatformAdmin(caller);
        if (!store.deleteProvider(id)) {
            throw new AiCatalogException("no such AI provider");
        }
        audit(
                caller,
                PROVIDER_DELETE,
                AuditTargets.AI_PROVIDER + id,
                AuditDetails.of("providerId", id, "removed", true));
    }

    public void sortProviders(Principal caller, List<UUID> ids) {
        requirePlatformAdmin(caller);
        List<Provider> all = store.listProviders();
        AiCatalogValidation.validateIds(ids, all.stream().map(Provider::id).toList(), "provider");
        store.updateProviderSort(ids);
        audit(
                caller,
                PROVIDER_UPDATE,
                AuditTargets.AI_PROVIDER,
                AuditDetails.of("count", ids.size(), "result", "sorted"));
    }

    public List<ModelView> models(Principal caller, UUID providerId, String type) {
        requireRead(caller);
        if (providerId != null && store.findProvider(providerId).isEmpty()) {
            throw new AiCatalogException("no such AI provider");
        }
        boolean platformAdmin = isPlatformAdmin();
        boolean manager = canManageTenant(caller) || platformAdmin;
        return views.models(caller, providerId, type, platformAdmin, manager);
    }

    public ModelView modelView(Principal caller, Model model) {
        return views.modelView(caller, model);
    }

    public Model createModel(Principal caller, Model input) {
        requirePlatformAdmin(caller);
        validation.validateModel(input);
        Instant now = clock.instant();
        Model model = new Model(
                UUID.randomUUID(),
                input.providerId(),
                input.modelType(),
                input.modelName(),
                input.displayName(),
                Map.of(),
                // Reasoning parameters stay dropped in P0, but the capability flags ride on extData: the
                // console sends toolCalling and resolveToolChat reads exactly this key, so dropping it
                // would leave every tool path permanently unreachable.
                input.extData() == null ? Map.of() : Map.copyOf(input.extData()),
                input.sortOrder(),
                input.enabled(),
                now,
                now);
        store.createModel(model);
        audit(
                caller,
                MODEL_CREATE,
                AuditTargets.AI_MODEL + model.id(),
                AuditDetails.of("modelId", model.id(), "providerId", model.providerId(), "model", model.modelName()));
        return model;
    }

    public Model updateModel(Principal caller, UUID id, Model input) {
        requirePlatformAdmin(caller);
        Model previous = store.findModel(id).orElseThrow(() -> new AiCatalogException("no such AI model"));
        validation.validateModel(input);
        if (!previous.providerId().equals(input.providerId())
                || !previous.modelType().equals(input.modelType())) {
            throw new IllegalArgumentException("providerId and modelType cannot be changed after creation");
        }
        Model model = new Model(
                id,
                input.providerId(),
                input.modelType(),
                input.modelName(),
                input.displayName(),
                previous.defaultParams(),
                input.extData() == null ? Map.of() : Map.copyOf(input.extData()),
                input.sortOrder(),
                input.enabled(),
                previous.createdAt(),
                clock.instant());
        unitOfWork.run(() -> {
            store.updateModel(model);
            if (!model.enabled()) {
                store.clearModelDefault(id);
            }
        });
        audit(
                caller,
                MODEL_UPDATE,
                AuditTargets.AI_MODEL + id,
                AuditDetails.of("modelId", id, "enabled", model.enabled()));
        return model;
    }

    public void deleteModel(Principal caller, UUID id) {
        requirePlatformAdmin(caller);
        if (!store.deleteModel(id)) {
            throw new AiCatalogException("no such AI model");
        }
        audit(caller, MODEL_DELETE, AuditTargets.AI_MODEL + id, AuditDetails.of("modelId", id, "removed", true));
    }

    public void sortModels(Principal caller, List<UUID> ids, UUID providerId) {
        requirePlatformAdmin(caller);
        if (providerId == null) {
            throw new IllegalArgumentException("providerId is required when sorting models");
        }
        List<Model> all = store.listModels(providerId, null);
        AiCatalogValidation.validateIds(ids, all.stream().map(Model::id).toList(), "model");
        store.updateModelSort(ids);
        audit(caller, MODEL_UPDATE, AuditTargets.AI_MODEL, AuditDetails.of("count", ids.size(), "result", "sorted"));
    }

    public void putCredential(Principal caller, UUID providerId, String apiKey) {
        requireTenantManager(caller);
        validation.requireProvider(providerId);
        if (apiKey == null || apiKey.isBlank() || apiKey.length() > 2048) {
            throw new IllegalArgumentException("apiKey is required and at most 2048 characters");
        }
        Instant now = clock.instant();
        store.saveCredential(new Credential(caller.tenant(), providerId, cipher.seal(apiKey.trim()), now));
        audit(
                caller,
                CREDENTIAL_PUT,
                AuditTargets.AI_CREDENTIAL + providerId,
                AuditDetails.of("providerId", providerId, "status", "saved"));
    }

    public void deleteCredential(Principal caller, UUID providerId) {
        requireTenantManager(caller);
        boolean removed = store.deleteCredential(caller.tenant(), providerId);
        audit(
                caller,
                CREDENTIAL_DELETE,
                AuditTargets.AI_CREDENTIAL + providerId,
                AuditDetails.of("providerId", providerId, "removed", removed));
    }

    public ModelView preference(
            Principal caller, UUID modelId, Boolean enabled, Boolean isDefault, Map<String, Object> params) {
        requireTenantManager(caller);
        Model model = store.findModel(modelId).orElseThrow(() -> new AiCatalogException("no such AI model"));
        if (params != null && !params.isEmpty()) {
            throw new IllegalArgumentException("parameter overrides are not available in P0");
        }
        Preference previous = store.findPreference(caller.tenant(), modelId).orElse(null);
        boolean defaultModel = Boolean.TRUE.equals(isDefault)
                || (previous != null
                        && previous.defaultModel()
                        && !Boolean.FALSE.equals(isDefault)
                        && !Boolean.FALSE.equals(enabled));
        boolean selected = defaultModel
                || Boolean.TRUE.equals(enabled)
                || (enabled == null && previous != null && previous.enabled());
        String defaultType = defaultModel ? model.modelType() : null;
        Preference preference = new Preference(
                caller.tenant(), modelId, selected, defaultModel, defaultType, Map.of(), clock.instant());
        unitOfWork.run(() -> {
            if (defaultModel) {
                store.clearDefaults(caller.tenant(), model.modelType());
            }
            store.savePreference(preference);
        });
        audit(
                caller,
                MODEL_PREFERENCE,
                AuditTargets.AI_MODEL + modelId,
                AuditDetails.of(
                        "modelId", modelId, "enabled", selected, "result", defaultModel ? "default" : "updated"));
        return models(caller, model.providerId(), model.modelType()).stream()
                .filter(view -> view.id().equals(modelId))
                .findFirst()
                .orElseThrow(() -> new AiCatalogException("no such AI model"));
    }

    private void requireRead(Principal caller) {
        if (isPlatformAdmin()) {
            return;
        }
        RoleBasedAuthorizer.require(caller, Action.USE_AI_CHAT, caller.tenant());
    }

    private void requireTenantManager(Principal caller) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_TENANT_AI_MODELS, caller.tenant());
    }

    private void requirePlatformAdmin(Principal caller) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_AI_PROVIDERS, caller.tenant());
    }

    private static boolean isPlatformAdmin() {
        var snapshot = PermissionContext.current();
        return snapshot != null && snapshot.platformAdmin();
    }

    private boolean canManageTenant(Principal caller) {
        return RoleBasedAuthorizer.allows(caller, Action.MANAGE_TENANT_AI_MODELS, caller.tenant());
    }

    private void audit(Principal caller, String action, String target, String detail) {
        String admitted = AuditDetails.checked(detail);
        unitOfWork.run(() ->
                audit.append(AuditEvent.of(caller.tenant(), caller.id(), action, target, admitted, clock.instant())));
    }
}
