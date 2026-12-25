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

import org.springframework.web.client.RestClient;

/**
 * Builds the {@link RestClient.Builder} a service uses for its outbound {@code /internal/**} calls.
 *
 * <p>The token stamping is one shape rather than six copies: every peer builder in the split had grown the
 * same five lines, and a second header or a different blank-token rule would have been a call that quietly
 * skipped the door. A blank token keeps the standalone/CI posture - no header, no check - which is the same
 * decision the server-side filter makes.
 */
public final class InternalServiceClientBuilders {

    private InternalServiceClientBuilders() {}

    /** A builder carrying the shared service token when one is configured, and no interceptor when it is not. */
    public static RestClient.Builder builderFor(String internalToken) {
        RestClient.Builder builder = RestClient.builder();
        if (internalToken != null && !internalToken.isBlank()) {
            builder.requestInterceptor(new InternalServiceTokenInterceptor(internalToken));
        }
        return builder;
    }
}
