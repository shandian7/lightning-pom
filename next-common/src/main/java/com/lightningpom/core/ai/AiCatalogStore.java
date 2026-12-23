package com.lightningpom.core.ai;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.asset.SealedSecret;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Platform AI catalog plus tenant-scoped keys and model preferences. */
public interface AiCatalogStore {

    record Provider(
            UUID id,
            String providerCode,
            String name,
            String logoKey,
            String baseUrl,
            List<String> capabilities,
            int sortOrder,
            boolean enabled,
            Instant createdAt,
            Instant updatedAt) {}

    record Model(
            UUID id,
            UUID providerId,
            String modelType,
            String modelName,
            String displayName,
            Map<String, Object> defaultParams,
            Map<String, Object> extData,
            int sortOrder,
            boolean enabled,
            Instant createdAt,
            Instant updatedAt) {}

    record Credential(TenantId tenant, UUID providerId, SealedSecret sealed, Instant updatedAt) {}

    record Preference(
            TenantId tenant,
            UUID modelId,
            boolean enabled,
            boolean defaultModel,
            String defaultType,
            Map<String, Object> paramsOverride,
            Instant updatedAt) {}

    List<Provider> listProviders();

    Optional<Provider> findProvider(UUID id);

    void createProvider(Provider provider);

    void updateProvider(Provider provider);

    int countProviderModels(UUID providerId);

    int countProviderCredentials(UUID providerId);

    boolean deleteProvider(UUID id);

    void updateProviderSort(List<UUID> ids);

    List<Model> listModels(UUID providerId, String modelType);

    Optional<Model> findModel(UUID id);

    void createModel(Model model);

    void updateModel(Model model);

    int countModelPreferences(UUID modelId);

    boolean deleteModel(UUID id);

    void updateModelSort(List<UUID> ids);

    List<Credential> listCredentials(TenantId tenant);

    Optional<Credential> findCredential(TenantId tenant, UUID providerId);

    void saveCredential(Credential credential);

    boolean deleteCredential(TenantId tenant, UUID providerId);

    List<Preference> listPreferences(TenantId tenant);

    Optional<Preference> findPreference(TenantId tenant, UUID modelId);

    void clearDefaults(TenantId tenant, String modelType);

    /** Clears tenant enablement/default markers after a global model/provider is disabled. */
    void clearModelDefault(UUID modelId);

    void clearProviderDefaults(UUID providerId);

    void savePreference(Preference preference);
}
