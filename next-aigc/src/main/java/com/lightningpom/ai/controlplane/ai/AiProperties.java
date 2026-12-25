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
package com.lightningpom.ai.controlplane.ai;

import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Deployment-level adapter settings.
 *
 * <p>A request can never carry an endpoint or model, and the platform catalogue (providers written
 * under {@code MANAGE_AI_PROVIDERS}, audited on every change) is what bounds which models exist -
 * so there are no deployment-side model defaults any more: a tenant with neither a usable
 * catalogue row nor its own sealed {@code AI_*} variables resolves to nothing ({@code NONE}), and
 * the console says so and points at Model settings instead of silently calling some injected
 * default. Values here are metadata; no key material is ever held in a Spring property.
 */
@ConfigurationProperties(prefix = "lightningpom.ai")
public record AiProperties(int timeoutSeconds) {

    public static final String MODEL_VARIABLE = "AI_MODEL";
    public static final String BASE_URL_VARIABLE = "AI_BASE_URL";
    public static final String API_KEY_VARIABLE = "AI_API_KEY";
    public static final String EMBEDDING_MODEL_VARIABLE = "AI_EMBEDDING_MODEL";

    public AiProperties {
        timeoutSeconds = timeoutSeconds <= 0 ? 30 : timeoutSeconds;
    }

    /** A saved endpoint must parse as an absolute URI with a host; anything else is a form error, not a policy refusal. */
    public boolean isValidBaseUrl(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return false;
        }
        try {
            URI uri = URI.create(baseUrl);
            return uri.isAbsolute() && uri.getHost() != null && uri.getScheme() != null;
        } catch (IllegalArgumentException _) {
            return false;
        }
    }
}
