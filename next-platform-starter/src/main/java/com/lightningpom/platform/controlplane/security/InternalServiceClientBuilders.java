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
package com.lightningpom.platform.controlplane.security;

import java.net.http.HttpClient;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * Builds the {@link RestClient.Builder} a service uses for its outbound {@code /internal/**} calls.
 *
 * <p>One shape rather than six copies: every peer builder in the split had grown the same five lines, and a
 * second header or a different blank-token rule would have been a call that quietly skipped the door. A
 * builder created from {@link InternalServiceAuth} also carries bounded connect/read timeouts, so an
 * unreachable peer fails as a refusal instead of parking the calling request thread indefinitely.
 */
public final class InternalServiceClientBuilders {

    private InternalServiceClientBuilders() {}

    /** Legacy builder that stamps the raw token when configured; kept for tests and raw-token call sites. */
    public static RestClient.Builder builderFor(String internalToken) {
        RestClient.Builder builder = RestClient.builder();
        if (internalToken != null && !internalToken.isBlank()) {
            builder.requestInterceptor(new InternalServiceTokenInterceptor(internalToken));
        }
        return builder;
    }

    /**
     * Builder carrying signed per-request tokens and bounded timeouts when the deployment configured a key.
     *
     * <p>The {@code HttpClient} is owned by the factory for the lifetime of the {@code RestClient} built from
     * this builder and is shared across its requests; closing it inside this method would break the client.
     */
    @SuppressWarnings("PMD.CloseResource")
    public static RestClient.Builder builderFor(InternalServiceAuth auth) {
        RestClient.Builder builder = RestClient.builder();
        if (auth == null || !auth.enabled()) {
            return builder;
        }
        builder.requestInterceptor(new InternalServiceTokenInterceptor(auth));
        HttpClient client = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(auth.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(auth.requestTimeout());
        builder.requestFactory(factory);
        return builder;
    }
}
