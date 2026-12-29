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

import java.io.IOException;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

/**
 * Stamps a signed, short-lived service token onto every outbound peer call.
 *
 * <p>The matching server half is {@link InternalServiceTokenFilter}: an internal route refuses a caller that
 * cannot present a token accepted for its own audience and request. Attaching it to the peer-only
 * {@code RestClient.Builder} means no client has to remember the header, and - because that builder is never
 * used for a public provider or model call - the token cannot leak to an external host. An unset key adds no
 * header, which is exactly the standalone posture where the server half is also off.
 *
 * <p>The legacy {@code (String)} constructor is kept for tests and single-token call sites: it stamps the raw
 * token without issuer/audience claims, which the server accepts only while {@code signed-only} is off.
 */
public final class InternalServiceTokenInterceptor implements ClientHttpRequestInterceptor {

    private final InternalServiceAuth auth;
    private final String legacyToken;

    public InternalServiceTokenInterceptor(String token) {
        this.auth = null;
        this.legacyToken = token == null || token.isBlank() ? null : token;
    }

    public InternalServiceTokenInterceptor(InternalServiceAuth auth) {
        this.auth = auth;
        this.legacyToken = null;
    }

    @Override
    public ClientHttpResponse intercept(HttpRequest request, byte[] body, ClientHttpRequestExecution execution)
            throws IOException {
        String value = auth != null
                ? auth.headerValue(
                        request.getMethod() == null
                                ? "GET"
                                : request.getMethod().name(),
                        request.getURI().getRawPath(),
                        request.getURI())
                : legacyToken;
        if (value != null) {
            request.getHeaders().set(InternalServiceTokenFilter.HEADER, value);
        }
        return execution.execute(request, body);
    }
}
