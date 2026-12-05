package com.lightningpom.controlplane.ai;

import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.variable.TenantVariableResolver;
import java.time.Clock;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The tenant-facing model call: authorize, resolve the two configuration levels, call out once, and put one
 * row on the audit chain either way.
 */
public final class AiService {

    public static final String ACTION = "ai.invoke";

    private final AiProperties properties;
    private final TenantVariableResolver variables;
    private final AiClient client;
    private final AuditRecorder audit;
    private final Clock clock;

    public AiService(
            AiProperties properties,
            TenantVariableResolver variables,
            AiClient client,
            AuditRecorder audit,
            Clock clock) {
        this.properties = properties;
        this.variables = variables;
        this.client = client;
        this.audit = audit;
        this.clock = clock;
    }

    public record EffectiveConfig(String model, String baseUrl, String apiKey, boolean tenantOverride) {}

    public record ConfigView(String model, String baseUrl, String apiKeyMasked, boolean tenantOverride) {}

    /** Reads the effective configuration without ever returning the key itself. */
    public ConfigView config(Principal caller) {
        EffectiveConfig effective = resolve(caller, false);
        return new ConfigView(
                effective.model(), effective.baseUrl(), mask(effective.apiKey()), effective.tenantOverride());
    }

    public String chat(Principal caller, String prompt, boolean structured, Consumer<String> delta) {
        EffectiveConfig effective = resolve(caller, true);
        if (!properties.allows(effective.baseUrl())) {
            throw new IllegalStateException("the configured model base URL is not on this deployment's allowlist");
        }
        long started = System.nanoTime();
        try {
            String answer = client.complete(
                    effective.baseUrl(), effective.apiKey(), effective.model(), prompt, structured, delta);
            record(caller, effective, "OK", answer.length(), started);
            return answer;
        } catch (IllegalStateException failure) {
            record(caller, effective, "FAILED", 0, started);
            throw failure;
        }
    }

    private EffectiveConfig resolve(Principal caller, boolean requireKey) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_TENANT_VARIABLES, caller.tenant());
        Map<String, String> values = variables.values(caller.tenant());
        String model = values.getOrDefault(AiProperties.MODEL_VARIABLE, properties.defaultModel());
        String baseUrl = values.getOrDefault(
                AiProperties.BASE_URL_VARIABLE, properties.allowedBaseUrls().get(0));
        String key = values.get(AiProperties.API_KEY_VARIABLE);
        if (model == null || model.isBlank() || baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalStateException("the AI supplier configuration is incomplete");
        }
        if (!properties.allowsModel(model)) {
            throw new IllegalStateException("the configured model is not on this deployment's allowlist");
        }
        if (requireKey && (key == null || key.isBlank())) {
            throw new IllegalStateException("no AI API key is configured for this tenant");
        }
        boolean override = values.containsKey(AiProperties.MODEL_VARIABLE)
                || values.containsKey(AiProperties.BASE_URL_VARIABLE)
                || values.containsKey(AiProperties.API_KEY_VARIABLE);
        return new EffectiveConfig(model, baseUrl, key, override);
    }

    private void record(Principal caller, EffectiveConfig effective, String status, int chars, long started) {
        long millis = (System.nanoTime() - started) / 1_000_000;
        String detail = AuditDetails.of(
                "model", effective.model(),
                "host", hostOf(effective.baseUrl()),
                "status", status,
                "chars", chars,
                "millis", millis);
        audit.append(AuditEvent.of(caller.tenant(), caller.id(), ACTION, AuditTargets.TENANT, detail, clock.instant()));
    }

    private static String hostOf(String baseUrl) {
        return java.net.URI.create(baseUrl).getHost();
    }

    private static String mask(String key) {
        return key == null || key.length() <= 4 ? "****" : "****" + key.substring(key.length() - 4);
    }
}
