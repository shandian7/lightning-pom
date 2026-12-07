package com.lightningpom.controlplane.ai;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Deployment-level defaults for the model adapter.
 *
 * <p>The second level of configuration is the tenant's own variables: {@code AI_MODEL}, {@code AI_BASE_URL},
 * {@code AI_EMBEDDING_MODEL} and the sealed {@code AI_API_KEY}. A caller cannot supply either endpoint or model on
 * a request - only a deployment may widen {@link #allowedBaseUrls()} or {@link #allowedModels()} - which is what
 * keeps the outbound hop from becoming an SSRF proxy or an arbitrary-model gateway. Values here are metadata; no
 * key material is ever held in a Spring property.
 */
@ConfigurationProperties(prefix = "lightningpom.ai")
public record AiProperties(
        List<String> allowedBaseUrls,
        String defaultModel,
        int timeoutSeconds,
        List<String> allowedModels,
        String defaultEmbeddingModel,
        List<String> allowedProviderHosts) {

    public static final String MODEL_VARIABLE = "AI_MODEL";
    public static final String BASE_URL_VARIABLE = "AI_BASE_URL";
    public static final String API_KEY_VARIABLE = "AI_API_KEY";
    public static final String EMBEDDING_MODEL_VARIABLE = "AI_EMBEDDING_MODEL";

    public AiProperties {
        allowedBaseUrls = allowedBaseUrls == null || allowedBaseUrls.isEmpty()
                ? List.of("https://api.openai.com/v1")
                : List.copyOf(allowedBaseUrls);
        defaultModel = defaultModel == null || defaultModel.isBlank() ? "gpt-4o-mini" : defaultModel;
        defaultEmbeddingModel = defaultEmbeddingModel == null || defaultEmbeddingModel.isBlank()
                ? "text-embedding-3-small"
                : defaultEmbeddingModel;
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
        List<String> models = allowedModels == null ? new ArrayList<>() : new ArrayList<>(allowedModels);
        models.removeIf(model -> model == null || model.isBlank());
        if (!models.contains(defaultModel)) {
            models.add(defaultModel);
        }
        if (!models.contains(defaultEmbeddingModel)) {
            models.add(defaultEmbeddingModel);
        }
        allowedModels = List.copyOf(models);
        allowedProviderHosts = allowedProviderHosts == null
                ? List.of()
                : allowedProviderHosts.stream()
                        .filter(host -> host != null && !host.isBlank())
                        .map(String::trim)
                        .map(String::toLowerCase)
                        .toList();
    }

    public boolean allows(String baseUrl) {
        return allowedBaseUrls.contains(baseUrl);
    }

    public boolean allowsModel(String model) {
        return model != null && allowedModels.contains(model);
    }

    /** Catalog URLs may name an explicitly widened deployment host; exact legacy URLs remain allowed. */
    public boolean allowsCatalogBaseUrl(String baseUrl) {
        if (baseUrl == null) {
            return false;
        }
        if (allows(baseUrl)) {
            return true;
        }
        if (allowedProviderHosts.isEmpty()) {
            return false;
        }
        try {
            URI uri = URI.create(baseUrl);
            String host = uri.getHost();
            if (host == null || uri.getScheme() == null) {
                return false;
            }
            boolean loopback = "localhost".equals(host) || "127.0.0.1".equals(host);
            if (!loopback && !"https".equalsIgnoreCase(uri.getScheme())) {
                return false;
            }
            return allowedProviderHosts.contains(host.toLowerCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException _) {
            return false;
        }
    }
}
