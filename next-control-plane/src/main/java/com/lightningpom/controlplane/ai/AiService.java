package com.lightningpom.controlplane.ai;

import com.lightningpom.core.ai.AiCatalogStore;
import com.lightningpom.core.ai.AiCatalogStore.Model;
import com.lightningpom.core.ai.AiCatalogStore.Preference;
import com.lightningpom.core.ai.AiCatalogStore.Provider;
import com.lightningpom.core.ai.AiProviderKeyCipher;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.variable.TenantVariableResolver;
import java.net.http.HttpTimeoutException;
import java.time.Clock;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Stream;

/** Resolves catalog, legacy and deployment configuration, then performs one audited model call. */
public final class AiService {

    public static final String PROVIDER_CHECK = "ai.provider.check";

    public static final String ACTION = "ai.invoke";

    private final AiProperties properties;
    private final TenantVariableResolver variables;
    private final AiClient client;
    private final AuditRecorder audit;
    private final Clock clock;
    private final AiCatalogStore catalog;
    private final AiProviderKeyCipher cipher;

    public AiService(
            AiProperties properties,
            TenantVariableResolver variables,
            AiClient client,
            AuditRecorder audit,
            Clock clock) {
        this(properties, variables, client, audit, clock, null, null);
    }

    public AiService(
            AiProperties properties,
            TenantVariableResolver variables,
            AiClient client,
            AuditRecorder audit,
            Clock clock,
            AiCatalogStore catalog,
            AiProviderKeyCipher cipher) {
        this.properties = properties;
        this.variables = variables;
        this.client = client;
        this.audit = audit;
        this.clock = clock;
        this.catalog = catalog;
        this.cipher = cipher;
    }

    public record EffectiveConfig(
            String model,
            String baseUrl,
            String apiKey,
            boolean tenantOverride,
            String source,
            UUID modelId,
            UUID providerId,
            String providerName,
            String displayName,
            String modelType) {}

    /** Kept for the original service test/API shape; the controller maps the richer view. */
    public record ConfigView(String model, String baseUrl, String apiKeyMasked, boolean tenantOverride) {}

    public void requireChat(Principal caller) {
        var snapshot = PermissionContext.current();
        if (snapshot != null && snapshot.platformAdmin()) {
            return;
        }
        RoleBasedAuthorizer.require(caller, Action.USE_AI_CHAT, caller.tenant());
    }

    public ConfigView config(Principal caller) {
        EffectiveConfig effective = resolve(caller, false, null, "CHAT").orElse(null);
        if (effective == null) {
            return new ConfigView(null, null, "****", false);
        }
        return new ConfigView(
                effective.model(), effective.baseUrl(), mask(effective.apiKey()), effective.tenantOverride());
    }

    public EffectiveConfig effective(Principal caller, String modelId) {
        if (modelId == null || modelId.isBlank()) {
            Optional<EffectiveConfig> usable = resolve(caller, true, null, "CHAT");
            if (usable.isPresent()) {
                return usable.get();
            }
        }
        return resolve(caller, false, modelId, "CHAT").orElse(null);
    }

    /** Resolves for a connection test without requiring a tenant preference row. */
    public EffectiveConfig forProviderCheck(Principal caller, UUID providerId, String temporaryKey) {
        requireChat(caller);
        Provider provider = catalog.findProvider(providerId)
                .orElseThrow(() -> new com.lightningpom.core.ai.AiCatalogException("no such AI provider"));
        String key = temporaryKey;
        if (key == null || key.isBlank()) {
            key = catalog.findCredential(caller.tenant(), providerId)
                    .map(credential -> cipher.open(credential.sealed()))
                    .orElse(null);
        }
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("an API key is required for the connection test");
        }
        if (key.length() > 2048) {
            throw new IllegalArgumentException("apiKey is at most 2048 characters");
        }
        if (!properties.isValidBaseUrl(provider.baseUrl())) {
            throw new IllegalArgumentException("the provider base URL must be an absolute URI");
        }
        Map<UUID, Preference> preferences = new HashMap<>();
        for (Preference preference : catalog.listPreferences(caller.tenant())) {
            preferences.put(preference.modelId(), preference);
        }
        List<Model> models = catalog.listModels(providerId, null).stream()
                .filter(Model::enabled)
                .sorted(Comparator.comparing(Model::modelType)
                        .thenComparingInt(Model::sortOrder)
                        .thenComparing(Model::modelName))
                .toList();
        Model selected = models.stream()
                .filter(model -> {
                    Preference preference = preferences.get(model.id());
                    return preference != null && preference.enabled();
                })
                .findFirst()
                .orElse(models.isEmpty() ? null : models.getFirst());
        if (selected == null) {
            throw new IllegalArgumentException("the provider has no enabled model to test");
        }
        return new EffectiveConfig(
                selected.modelName(),
                provider.baseUrl(),
                key,
                false,
                "PROVIDER",
                selected.id(),
                provider.id(),
                provider.name(),
                selected.displayName(),
                selected.modelType());
    }

    public boolean legacyVariablesPresent(Principal caller) {
        return hasLegacyVariables(variables.values(caller.tenant()));
    }

    public boolean chatAvailable(Principal caller) {
        try {
            return resolve(caller, true, null, "CHAT")
                    .map(config -> properties.isValidBaseUrl(config.baseUrl()))
                    .orElse(false);
        } catch (RuntimeException _) {
            // swallow: a configuration that cannot resolve is a capability answer, not a request failure;
            // the chat screen disables the action and the invoke path still records its own audited refusal.
            return false;
        }
    }

    public record CheckResult(boolean ok, String category, String detail, String model) {}

    /** Internal embedding hop for RAG; the caller is a tenant-scoped system component, not an HTTP principal. */
    public EffectiveConfig resolveEmbedding(com.lightningpom.core.TenantId tenant) {
        return resolveForTenant(tenant, true, null, "EMBEDDING")
                .orElseThrow(
                        () -> new IllegalStateException("no embedding model/API key is configured for this tenant"));
    }

    public CheckResult check(Principal caller, UUID providerId, String temporaryKey) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_TENANT_AI_MODELS, caller.tenant());
        EffectiveConfig effective = forProviderCheck(caller, providerId, temporaryKey);
        String category = "OK";
        String detail = "connection succeeded";
        try {
            if ("EMBEDDING".equals(effective.modelType())) {
                client.probeEmbedding(effective.baseUrl(), effective.apiKey(), effective.model());
            } else {
                client.complete(
                        effective.baseUrl(),
                        effective.apiKey(),
                        effective.model(),
                        List.of(new AiChatMessage("user", "ping")),
                        false,
                        _ -> {});
            }
        } catch (RuntimeException failure) {
            category = classify(failure);
            detail = categoryDetail(category);
        }
        audit.append(AuditEvent.of(
                caller.tenant(),
                caller.id(),
                PROVIDER_CHECK,
                AuditTargets.AI_PROVIDER + providerId,
                AuditDetails.of(
                        "providerId",
                        providerId,
                        "model",
                        effective.model(),
                        "category",
                        category,
                        "result",
                        "OK".equals(category) ? "ok" : "failed"),
                clock.instant()));
        return new CheckResult("OK".equals(category), category, detail, effective.model());
    }

    private static String classify(RuntimeException failure) {
        String message =
                failure.getMessage() == null ? "" : failure.getMessage().toLowerCase(Locale.ROOT);
        if (message.contains("timeout") || failure.getCause() instanceof HttpTimeoutException) {
            return "TIMEOUT";
        }
        if (message.contains("401") || message.contains("403") || message.contains("api key")) {
            return "AUTH";
        }
        if (message.contains("429") || message.contains("quota") || message.contains("rate limit")) {
            return "RATE_LIMIT";
        }
        if (message.contains("404") || message.contains("model") || message.contains("400")) {
            return "MODEL";
        }
        if (message.contains("interrupted")) {
            return "TIMEOUT";
        }
        return "UNREACHABLE";
    }

    private static String categoryDetail(String category) {
        return switch (category) {
            case "AUTH" -> "the provider rejected the API key or permission";
            case "MODEL" -> "the selected model is unavailable or rejected by the provider";
            case "RATE_LIMIT" -> "the provider rate limit or quota was exhausted";
            case "TIMEOUT" -> "the provider connection timed out";
            case "INVALID_REQUEST" -> "the provider rejected the test request";
            default -> "the provider endpoint could not be reached";
        };
    }

    public boolean embeddingAvailable(Principal caller) {
        try {
            return resolve(caller, true, null, "EMBEDDING")
                    .map(config -> properties.isValidBaseUrl(config.baseUrl()))
                    .orElse(false);
        } catch (RuntimeException _) {
            // swallow: an embedding configuration that cannot resolve disables only that capability;
            // callers see false instead of an HTTP error and no model call is attempted.
            return false;
        }
    }

    public String chat(
            Principal caller,
            List<AiChatMessage> messages,
            String modelId,
            boolean structured,
            Consumer<String> delta) {
        EffectiveConfig effective = resolve(caller, true, modelId, "CHAT")
                .orElseThrow(() -> new IllegalStateException("no usable AI model is configured for this tenant"));
        boolean endpointAllowed = properties.isValidBaseUrl(effective.baseUrl());
        if (!endpointAllowed) {
            throw new IllegalStateException("the configured model base URL is not an absolute URI");
        }
        long started = System.nanoTime();
        try {
            String answer = client.complete(
                    effective.baseUrl(), effective.apiKey(), effective.model(), messages, structured, delta);
            record(caller, effective, "OK", answer.length(), started);
            return answer;
        } catch (RuntimeException failure) {
            record(caller, effective, "FAILED", 0, started);
            throw failure;
        }
    }

    /** Resolves the same tenant/model/key path as chat and additionally requires explicit tool support. */
    public EffectiveConfig resolveToolChat(Principal caller, String modelId) {
        EffectiveConfig effective = resolve(caller, true, modelId, "CHAT")
                .orElseThrow(() -> new AiToolsUnsupportedException("no usable AI model is configured for this tenant"));
        if (effective.modelId() == null || catalog == null) {
            throw new AiToolsUnsupportedException("tool calling requires a catalogued AI model with toolCalling=true");
        }
        Model model = catalog.findModel(effective.modelId())
                .orElseThrow(() -> new AiToolsUnsupportedException("the selected AI model is unavailable"));
        Object toolCalling = model.extData() == null ? null : model.extData().get("toolCalling");
        if (!Boolean.TRUE.equals(toolCalling)) {
            throw new AiToolsUnsupportedException("the selected AI model is not marked as supporting tool calling");
        }
        if (!properties.isValidBaseUrl(effective.baseUrl())) {
            throw new IllegalStateException("the configured model base URL is not an absolute URI");
        }
        return effective;
    }

    /** One aggregate completion audit for a request that may have made several model rounds. */
    public void recordToolChat(Principal caller, EffectiveConfig effective, String status, ToolChatAudit summary) {
        String detail = AuditDetails.of(
                "model", effective.model(),
                "providerId", effective.providerId() == null ? "legacy" : effective.providerId(),
                "status", status,
                "chars", summary.responseChars(),
                "millis", summary.elapsedMillis(),
                "modelRounds", summary.modelRounds(),
                "toolCalls", summary.toolCalls(),
                "toolFailures", summary.toolFailures(),
                "cancelled", summary.cancelled());
        audit.append(AuditEvent.of(caller.tenant(), caller.id(), ACTION, AuditTargets.TENANT, detail, clock.instant()));
    }

    /** Legacy single-prompt entry point. */
    public String chat(Principal caller, String prompt, boolean structured, Consumer<String> delta) {
        return chat(caller, List.of(new AiChatMessage("user", prompt)), null, structured, delta);
    }

    private Optional<EffectiveConfig> resolve(Principal caller, boolean requireKey, String modelId, String type) {
        requireChat(caller);
        return resolveForTenant(caller.tenant(), requireKey, modelId, type);
    }

    private Optional<EffectiveConfig> resolveForTenant(
            com.lightningpom.core.TenantId tenant, boolean requireKey, String modelId, String type) {
        Map<String, String> values = variables.values(tenant);
        if (catalog != null && cipher != null) {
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
            if (!candidates.isEmpty()) {
                return Optional.of(candidates.getFirst().effective());
            }
        } else if (modelId != null && !modelId.isBlank()) {
            throw new com.lightningpom.core.ai.AiCatalogException("the selected AI model is unavailable");
        }

        // Only the tenant's own sealed variables feed this branch now; without them (and without a
        // catalogue row above) there is no model to call - source NONE, and the console points the
        // operator at Model settings instead of silently using some deployment default.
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
        return Optional.of(new EffectiveConfig(model, baseUrl, key, true, "LEGACY", null, null, null, null, type));
    }

    private record CatalogCandidate(Provider provider, Model model, String key, Preference preference) {
        EffectiveConfig effective() {
            return new EffectiveConfig(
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

    private static boolean hasLegacyVariables(Map<String, String> values) {
        return values.containsKey(AiProperties.MODEL_VARIABLE)
                || values.containsKey(AiProperties.BASE_URL_VARIABLE)
                || values.containsKey(AiProperties.API_KEY_VARIABLE)
                || values.containsKey(AiProperties.EMBEDDING_MODEL_VARIABLE);
    }

    private void record(Principal caller, EffectiveConfig effective, String status, int chars, long started) {
        long millis = (System.nanoTime() - started) / 1_000_000;
        String detail = AuditDetails.of(
                "model", effective.model(),
                "providerId", effective.providerId() == null ? "legacy" : effective.providerId(),
                "status", status,
                "chars", chars,
                "millis", millis);
        audit.append(AuditEvent.of(caller.tenant(), caller.id(), ACTION, AuditTargets.TENANT, detail, clock.instant()));
    }

    private static String mask(String key) {
        return key == null || key.length() <= 4 ? "****" : "****" + key.substring(key.length() - 4);
    }
}
