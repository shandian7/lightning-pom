package com.lightningpom.controlplane.ai;

import java.net.URI;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Deployment-level defaults for the model adapter.
 *
 * <p>The second level of configuration is the tenant's own variables: {@code AI_MODEL}, {@code AI_BASE_URL}
 * and the sealed {@code AI_API_KEY}. A caller cannot supply either endpoint or model on a request - only a
 * deployment may widen {@link #allowedBaseUrls()} - which is what keeps the outbound hop from becoming an
 * SSRF proxy. Values here are metadata; no key material is ever held in a Spring property.
 */
@ConfigurationProperties(prefix = "lightningpom.ai")
public record AiProperties(List<String> allowedBaseUrls, String defaultModel, int timeoutSeconds) {

    public static final String MODEL_VARIABLE = "AI_MODEL";
    public static final String BASE_URL_VARIABLE = "AI_BASE_URL";
    public static final String API_KEY_VARIABLE = "AI_API_KEY";

    public AiProperties {
        allowedBaseUrls = allowedBaseUrls == null || allowedBaseUrls.isEmpty()
                ? List.of("https://api.openai.com/v1")
                : List.copyOf(allowedBaseUrls);
        defaultModel = defaultModel == null || defaultModel.isBlank() ? "gpt-4o-mini" : defaultModel;
        timeoutSeconds = timeoutSeconds <= 0 ? 30 : timeoutSeconds;
        for (String value : allowedBaseUrls) {
            URI uri = URI.create(value);
            if (uri.getHost() == null || uri.getScheme() == null) {
                throw new IllegalArgumentException("an allowed AI base URL must be absolute: " + value);
            }
            boolean loopback =
                    uri.getHost().equals("localhost") || uri.getHost().equals("127.0.0.1");
            if (!loopback && !uri.getScheme().equalsIgnoreCase("https")) {
                throw new IllegalArgumentException("a remote AI base URL must use https: " + value);
            }
        }
    }

    public boolean allows(String baseUrl) {
        return allowedBaseUrls.contains(baseUrl);
    }
}
