package com.lightningpom.ai.controlplane.api.groups;

import java.util.Map;
import java.util.UUID;

public final class AiCatalogServiceViewGroups {

    private AiCatalogServiceViewGroups() {}

    public record ModelViewIdentity(
            UUID id, UUID providerId, String providerCode, String providerName, boolean providerEnabled) {}

    public record ModelViewSpec(
            String modelType,
            String modelName,
            String displayName,
            Map<String, Object> defaultParams,
            Map<String, Object> extData) {}

    public record ModelViewState(
            int sortOrder,
            boolean enabled,
            boolean tenantEnabled,
            boolean isDefault,
            Map<String, Object> paramsOverride,
            boolean hasCredential,
            boolean usable) {}
}
