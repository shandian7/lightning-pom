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
package com.lightningpom.ai.controlplane.kb;

import com.lightningpom.ai.controlplane.ai.AiProperties;
import com.lightningpom.ai.controlplane.ai.AiService;
import com.lightningpom.ai.core.kb.KbEmbedder;
import com.lightningpom.ai.core.kb.KbEmbedding;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.variable.TenantVariableResolver;
import java.io.IOException;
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
        EmbeddingConfig config = resolveConfig(tenant);
        URI endpoint = requireAllowedEndpoint(config.baseUrl());
        HttpRequest request = embeddingRequest(endpoint, config.model(), text, config.key());
        HttpResponse<String> response = send(request);
        if (response.statusCode() != 200) {
            throw new IllegalStateException("the embedding endpoint answered " + response.statusCode());
        }
        return parse(response.body());
    }

    private record EmbeddingConfig(String model, String baseUrl, String key) {}

    private EmbeddingConfig resolveConfig(TenantId tenant) {
        String model;
        String baseUrl;
        String key;
        if (aiService != null) {
            AiService.EffectiveConfig effective = aiService.resolveEmbedding(tenant);
            model = effective.model();
            baseUrl = effective.baseUrl();
            key = effective.apiKey();
        } else {
            // Legacy assembly without the service: the tenant's own variables are still the only
            // source - no deployment default is injected any more.
            Map<String, String> values = variables.values(tenant);
            model = values.get(AiProperties.EMBEDDING_MODEL_VARIABLE);
            baseUrl = values.get(AiProperties.BASE_URL_VARIABLE);
            key = values.get(AiProperties.API_KEY_VARIABLE);
        }
        if (model == null || model.isBlank() || !properties.isValidBaseUrl(baseUrl)) {
            throw new IllegalStateException("no embedding model or endpoint is configured for this tenant");
        }
        if (key == null || key.isBlank()) {
            throw new IllegalStateException("no AI API key is configured for this tenant");
        }
        return new EmbeddingConfig(model, baseUrl, key);
    }

    private static URI requireAllowedEndpoint(String baseUrl) {
        URI endpoint = URI.create(baseUrl.replaceAll("/+$", "") + "/embeddings");
        if (!endpoint.getScheme().equalsIgnoreCase("https")
                && !endpoint.getHost().equals("localhost")
                && !endpoint.getHost().equals("127.0.0.1")) {
            throw new IllegalStateException("the embedding endpoint must be https or loopback");
        }
        return endpoint;
    }

    private HttpRequest embeddingRequest(URI endpoint, String model, String text, String key) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("input", text);
        body.put("dimensions", dimensions());
        body.put("encoding_format", "float");
        return HttpRequest.newBuilder(endpoint)
                .timeout(timeout)
                .header("Authorization", "Bearer " + key)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body), StandardCharsets.UTF_8))
                .build();
    }

    private HttpResponse<String> send(HttpRequest request) {
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("the embedding call was interrupted", interrupted);
        } catch (IOException failure) {
            throw new IllegalStateException("the embedding endpoint could not be reached", failure);
        }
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
