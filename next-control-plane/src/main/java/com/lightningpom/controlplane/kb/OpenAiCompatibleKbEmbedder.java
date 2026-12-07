package com.lightningpom.controlplane.kb;

import com.lightningpom.controlplane.ai.AiProperties;
import com.lightningpom.controlplane.ai.AiService;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.kb.KbEmbedder;
import com.lightningpom.core.kb.KbEmbedding;
import com.lightningpom.core.variable.TenantVariableResolver;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

/**
 * The hosted embedder: an OpenAI-compatible {@code POST /embeddings} call using the same deployment allowlist,
 * tenant base URL and sealed key as the chat adapter. The request asks for {@value KbEmbedding#DIMENSIONS}
 * dimensions, which is the width the three dialects already store, so switching from the offline fallback does
 * not move the schema.
 *
 * <p>The tenant never chooses the endpoint freely: the base URL and the model must both be on the deployment
 * allowlist before the request leaves the process, exactly like the chat hop.
 */
public final class OpenAiCompatibleKbEmbedder implements KbEmbedder {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final AiProperties properties;
    private final TenantVariableResolver variables;
    private final HttpClient http;
    private final Duration timeout;
    private final AiService aiService;

    public OpenAiCompatibleKbEmbedder(
            AiProperties properties, TenantVariableResolver variables, HttpClient http, Duration timeout) {
        this(properties, variables, http, timeout, null);
    }

    public OpenAiCompatibleKbEmbedder(
            AiProperties properties,
            TenantVariableResolver variables,
            HttpClient http,
            Duration timeout,
            AiService aiService) {
        this.properties = properties;
        this.variables = variables;
        this.http = http;
        this.timeout = timeout;
        this.aiService = aiService;
    }

    @Override
    public int dimensions() {
        return KbEmbedding.DIMENSIONS;
    }

    @Override
    public float[] embed(TenantId tenant, String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("cannot embed blank text");
        }
        String model;
        String baseUrl;
        String key;
        boolean catalogEndpoint = false;
        if (aiService != null) {
            AiService.EffectiveConfig effective = aiService.resolveEmbedding(tenant);
            model = effective.model();
            baseUrl = effective.baseUrl();
            key = effective.apiKey();
            catalogEndpoint = "PROVIDER".equals(effective.source());
        } else {
            Map<String, String> values = variables.values(tenant);
            model = values.getOrDefault(AiProperties.EMBEDDING_MODEL_VARIABLE, properties.defaultEmbeddingModel());
            baseUrl = values.getOrDefault(
                    AiProperties.BASE_URL_VARIABLE, properties.allowedBaseUrls().getFirst());
            key = values.get(AiProperties.API_KEY_VARIABLE);
        }
        boolean endpointAllowed =
                catalogEndpoint ? properties.allowsCatalogBaseUrl(baseUrl) : properties.allows(baseUrl);
        if (!endpointAllowed) {
            throw new IllegalStateException("the configured embedding base URL is not on this deployment's allowlist");
        }
        if (!properties.allowsModel(model)) {
            throw new IllegalStateException("the configured embedding model is not on this deployment's allowlist");
        }
        if (key == null || key.isBlank()) {
            throw new IllegalStateException("no AI API key is configured for this tenant");
        }

        URI endpoint = URI.create(baseUrl.replaceAll("/+$", "") + "/embeddings");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("input", text);
        body.put("dimensions", dimensions());
        body.put("encoding_format", "float");
        HttpRequest request = HttpRequest.newBuilder(endpoint)
                .timeout(timeout)
                .header("Authorization", "Bearer " + key)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body), StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("the embedding call was interrupted", interrupted);
        } catch (java.io.IOException failure) {
            throw new IllegalStateException("the embedding endpoint could not be reached", failure);
        }
        if (response.statusCode() != 200) {
            throw new IllegalStateException("the embedding endpoint answered " + response.statusCode());
        }
        return parse(response.body());
    }

    private float[] parse(String payload) {
        Map<?, ?> parsed = JSON.readValue(payload, Map.class);
        Object data = parsed.get("data");
        if (!(data instanceof List<?> rows) || rows.isEmpty() || !(rows.getFirst() instanceof Map<?, ?> row)) {
            throw new IllegalStateException("the embedding endpoint returned no vector");
        }
        Object values = row.get("embedding");
        if (!(values instanceof List<?> numbers) || numbers.size() != dimensions()) {
            throw new IllegalStateException(
                    "the embedding endpoint returned a vector that is not " + dimensions() + " dimensions");
        }
        float[] vector = new float[numbers.size()];
        for (int i = 0; i < numbers.size(); i++) {
            if (!(numbers.get(i) instanceof Number number)) {
                throw new IllegalStateException("the embedding endpoint returned a non-numeric vector");
            }
            vector[i] = number.floatValue();
        }
        normalize(vector);
        return vector;
    }

    private static void normalize(float[] vector) {
        double norm = 0;
        for (float value : vector) {
            norm += value * value;
        }
        if (norm == 0) {
            return;
        }
        float scale = (float) (1 / Math.sqrt(norm));
        for (int i = 0; i < vector.length; i++) {
            vector[i] *= scale;
        }
    }
}
