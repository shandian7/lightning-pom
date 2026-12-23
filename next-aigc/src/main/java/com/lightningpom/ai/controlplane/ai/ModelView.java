package com.lightningpom.ai.controlplane.ai;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.lightningpom.ai.controlplane.api.groups.AiCatalogServiceViewGroups.ModelViewIdentity;
import com.lightningpom.ai.controlplane.api.groups.AiCatalogServiceViewGroups.ModelViewSpec;
import com.lightningpom.ai.controlplane.api.groups.AiCatalogServiceViewGroups.ModelViewState;
import java.util.Map;
import java.util.UUID;

@SuppressWarnings("PMD.ExcessiveParameterList")
public record ModelView(
        @JsonUnwrapped ModelViewIdentity identity,
        @JsonUnwrapped ModelViewSpec spec,
        @JsonUnwrapped ModelViewState state) {
    public ModelView(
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
            boolean usable) {
        this(
                new ModelViewIdentity(id, providerId, providerCode, providerName, providerEnabled),
                new ModelViewSpec(modelType, modelName, displayName, defaultParams, extData),
                new ModelViewState(
                        sortOrder, enabled, tenantEnabled, isDefault, paramsOverride, hasCredential, usable));
    }

    public UUID id() {
        return identity.id();
    }

    public UUID providerId() {
        return identity.providerId();
    }

    public String providerCode() {
        return identity.providerCode();
    }

    public String providerName() {
        return identity.providerName();
    }

    public boolean providerEnabled() {
        return identity.providerEnabled();
    }

    public String modelType() {
        return spec.modelType();
    }

    public String modelName() {
        return spec.modelName();
    }

    public String displayName() {
        return spec.displayName();
    }

    public Map<String, Object> defaultParams() {
        return spec.defaultParams();
    }

    public Map<String, Object> extData() {
        return spec.extData();
    }

    public int sortOrder() {
        return state.sortOrder();
    }

    public boolean enabled() {
        return state.enabled();
    }

    public boolean tenantEnabled() {
        return state.tenantEnabled();
    }

    public boolean isDefault() {
        return state.isDefault();
    }

    public Map<String, Object> paramsOverride() {
        return state.paramsOverride();
    }

    public boolean hasCredential() {
        return state.hasCredential();
    }

    public boolean usable() {
        return state.usable();
    }
}
