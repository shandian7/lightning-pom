package com.lightningpom.controlplane.ai;

import com.lightningpom.core.ai.AiCatalogException;
import com.lightningpom.core.ai.AiCatalogStore;
import com.lightningpom.core.ai.AiCatalogStore.Credential;
import com.lightningpom.core.ai.AiCatalogStore.Model;
import com.lightningpom.core.ai.AiCatalogStore.Preference;
import com.lightningpom.core.ai.AiCatalogStore.Provider;
import com.lightningpom.core.ai.AiProviderKeyCipher;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.port.UnitOfWork;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.variable.TenantVariableResolver;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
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

    private static final Set<String> TYPES = Set.of("CHAT", "EMBEDDING");
    private static final Set<String> CAPABILITIES = TYPES;

    private final AiCatalogStore store;
    private final AiProviderKeyCipher cipher;
    private final AiProperties properties;
    private final TenantVariableResolver variables;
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
        this.properties = properties;
        this.variables = variables;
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

    public record ModelView(
            UUID id,
            UUID providerId,
            String providerCode,
            String providerName,
            boolean providerEnabled,
            String modelType,
            String modelName,
            String displayName,
            Map<String, Object> defaultParams,
            Map<String, Object> extData,
            int sortOrder,
            boolean enabled,
            boolean tenantEnabled,
            boolean isDefault,
            Map<String, Object> paramsOverride,
            boolean hasCredential,
            boolean usable) {}

    public List<ProviderView> providers(Principal caller) {
        requireRead(caller);
        // Only the platform administrator maintains the catalogue and therefore needs to see disabled
        // providers. A tenant manager still reads the catalog through the enabled-only view; otherwise an
        // OWNER would see a provider the product has already withdrawn from every tenant.
        boolean platformAdmin = isPlatformAdmin();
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

    public ProviderView providerView(Principal caller, Provider provider) {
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

    public Provider createProvider(Principal caller, Provider input) {
        requirePlatformAdmin();
        validateProvider(input, true);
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
        requirePlatformAdmin();
        Provider previous = store.findProvider(id).orElseThrow(() -> new AiCatalogException("no such AI provider"));
        validateProvider(input, false);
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
        requirePlatformAdmin();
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
        requirePlatformAdmin();
        List<Provider> all = store.listProviders();
        validateIds(ids, all.stream().map(Provider::id).toList(), "provider");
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
        boolean manager = canManageTenant(caller) || isPlatformAdmin();
        Map<UUID, Preference> preferences = new HashMap<>();
        for (Preference preference : store.listPreferences(caller.tenant())) {
            preferences.put(preference.modelId(), preference);
        }
        Map<UUID, Boolean> credentials = new HashMap<>();
        for (Credential credential : store.listCredentials(caller.tenant())) {
            credentials.put(credential.providerId(), true);
        }
        Map<UUID, Provider> providers = new HashMap<>();
        for (Provider provider : store.listProviders()) {
            providers.put(provider.id(), provider);
        }
        List<ModelView> out = new ArrayList<>();
        for (Model model : store.listModels(providerId, normalizeType(type))) {
            Provider provider = providers.get(model.providerId());
            if (provider == null) {
                continue;
            }
            Preference preference = preferences.get(model.id());
            boolean hasKey = credentials.containsKey(provider.id());
            boolean tenantEnabled = preference != null && preference.enabled();
            boolean usable = model.enabled()
                    && provider.enabled()
                    && tenantEnabled
                    && hasKey
                    && properties.allowsModel(model.modelName())
                    && properties.allowsCatalogBaseUrl(provider.baseUrl());
            if (!isPlatformAdmin() && (!provider.enabled() || !model.enabled())) {
                continue;
            }
            if (!manager && (!usable || !"CHAT".equals(model.modelType()))) {
                continue;
            }
            out.add(new ModelView(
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
                    usable));
        }
        out.sort(Comparator.comparingInt((ModelView view) -> providers
                        .getOrDefault(
                                view.providerId(),
                                new Provider(
                                        null,
                                        "",
                                        "",
                                        null,
                                        "",
                                        List.of(),
                                        Integer.MAX_VALUE,
                                        false,
                                        Instant.EPOCH,
                                        Instant.EPOCH))
                        .sortOrder())
                .thenComparingInt(ModelView::sortOrder)
                .thenComparing(ModelView::modelName));
        return List.copyOf(out);
    }

    public ModelView modelView(Principal caller, Model model) {
        Provider provider =
                store.findProvider(model.providerId()).orElseThrow(() -> new AiCatalogException("no such AI provider"));
        Preference preference =
                store.findPreference(caller.tenant(), model.id()).orElse(null);
        boolean hasCredential =
                store.findCredential(caller.tenant(), provider.id()).isPresent();
        boolean tenantEnabled = preference != null && preference.enabled();
        boolean usable = model.enabled()
                && provider.enabled()
                && tenantEnabled
                && hasCredential
                && properties.allowsModel(model.modelName())
                && properties.allowsCatalogBaseUrl(provider.baseUrl());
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
                hasCredential,
                usable);
    }

    public Model createModel(Principal caller, Model input) {
        requirePlatformAdmin();
        validateModel(input);
        Instant now = clock.instant();
        Model model = new Model(
                UUID.randomUUID(),
                input.providerId(),
                input.modelType(),
                input.modelName(),
                input.displayName(),
                Map.of(),
                Map.of(),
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
        requirePlatformAdmin();
        Model previous = store.findModel(id).orElseThrow(() -> new AiCatalogException("no such AI model"));
        validateModel(input);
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
                previous.extData(),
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
        requirePlatformAdmin();
        if (!store.deleteModel(id)) {
            throw new AiCatalogException("no such AI model");
        }
        audit(caller, MODEL_DELETE, AuditTargets.AI_MODEL + id, AuditDetails.of("modelId", id, "removed", true));
    }

    public void sortModels(Principal caller, List<UUID> ids, UUID providerId) {
        requirePlatformAdmin();
        if (providerId == null) {
            throw new IllegalArgumentException("providerId is required when sorting models");
        }
        List<Model> all = store.listModels(providerId, null);
        validateIds(ids, all.stream().map(Model::id).toList(), "model");
        store.updateModelSort(ids);
        audit(caller, MODEL_UPDATE, AuditTargets.AI_MODEL, AuditDetails.of("count", ids.size(), "result", "sorted"));
    }

    public void putCredential(Principal caller, UUID providerId, String apiKey) {
        requireTenantManager(caller);
        requireProvider(providerId);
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

    private void validateProvider(Provider input, boolean create) {
        if (input == null) {
            throw new IllegalArgumentException("a provider body is required");
        }
        String code = input.providerCode();
        if (code == null || !code.matches("[a-z0-9][a-z0-9_-]{0,63}")) {
            throw new IllegalArgumentException("providerCode must be 1-64 lowercase letters, digits, _ or -");
        }
        if (input.name() == null || input.name().isBlank() || input.name().length() > 128) {
            throw new IllegalArgumentException("provider name is required and at most 128 characters");
        }
        if (input.logoKey() != null && input.logoKey().length() > 200) {
            throw new IllegalArgumentException("logoKey is at most 200 characters");
        }
        String baseUrl = input.baseUrl();
        if (baseUrl == null || baseUrl.isBlank() || baseUrl.length() > 500) {
            throw new IllegalArgumentException("baseUrl is required and at most 500 characters");
        }
        try {
            URI uri = URI.create(baseUrl);
            boolean loopback = "localhost".equals(uri.getHost()) || "127.0.0.1".equals(uri.getHost());
            if (!uri.isAbsolute()
                    || uri.getHost() == null
                    || uri.getScheme() == null
                    || (!loopback && !"https".equalsIgnoreCase(uri.getScheme()))) {
                throw new IllegalArgumentException("baseUrl must be absolute; remote hosts require HTTPS");
            }
        } catch (IllegalArgumentException failure) {
            throw new IllegalArgumentException("baseUrl is not a valid AI endpoint", failure);
        }
        if (!properties.allowsCatalogBaseUrl(baseUrl)) {
            throw new IllegalArgumentException("baseUrl is not allowed by lightningpom.ai deployment policy");
        }
        if (input.capabilities() == null
                || input.capabilities().isEmpty()
                || !CAPABILITIES.containsAll(input.capabilities())
                || new HashSet<>(input.capabilities()).size()
                        != input.capabilities().size()) {
            throw new IllegalArgumentException("capabilities must be a non-empty unique subset of CHAT, EMBEDDING");
        }
        if (create && input.id() != null) {
            throw new IllegalArgumentException("provider id is assigned by the server");
        }
    }

    private void validateModel(Model input) {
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
        if (input.modelName() == null
                || input.modelName().isBlank()
                || input.modelName().length() > 200) {
            throw new IllegalArgumentException("modelName is required and at most 200 characters");
        }
        if (!properties.allowsModel(input.modelName())) {
            throw new IllegalArgumentException("modelName is not on the deployment model allowlist");
        }
        if (input.displayName() == null
                || input.displayName().isBlank()
                || input.displayName().length() > 200) {
            throw new IllegalArgumentException("displayName is required and at most 200 characters");
        }
    }

    private Provider requireProvider(UUID id) {
        return store.findProvider(id).orElseThrow(() -> new AiCatalogException("no such AI provider"));
    }

    private static String normalizeType(String type) {
        if (type == null || type.isBlank()) {
            return null;
        }
        String normalized = type.trim().toUpperCase(Locale.ROOT);
        if (!TYPES.contains(normalized)) {
            throw new IllegalArgumentException("type must be CHAT or EMBEDDING");
        }
        return normalized;
    }

    private static void validateIds(List<UUID> ids, List<UUID> all, String family) {
        if (ids == null
                || ids.size() != all.size()
                || new HashSet<>(ids).size() != ids.size()
                || !new HashSet<>(ids).equals(new HashSet<>(all))) {
            throw new IllegalArgumentException("ids must contain every " + family + " exactly once");
        }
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

    private void requirePlatformAdmin() {
        if (!isPlatformAdmin()) {
            throw new AuthorizationException("only a platform administrator may manage the AI catalog");
        }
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
