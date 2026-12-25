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

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Gives every request a correlation id and puts it where the logs can read it. A caller may supply its own
 * {@code X-Request-Id} (a gateway tracing a call across services); otherwise one is minted here. The id rides
 * in the MDC for the life of the request, is echoed on the response so a caller can quote it, and is cleared
 * afterwards so a pooled thread never leaks one request's id into the next.
 *
 * <p>An incoming id is accepted only if it is a bounded token of id-shaped characters: a header is caller
 * input, and a value carrying a newline or control character would forge a second line in the log. Anything
 * else is replaced with a fresh id rather than trusted.
 */
public final class RequestIdFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-Request-Id";
    public static final String MDC_KEY = "requestId";
    private static final int MAX_ID_CHARS = 64;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String requestId = sanitize(request.getHeader(HEADER));
        MDC.put(MDC_KEY, requestId);
        response.setHeader(HEADER, requestId);
        try {
            chain.doFilter(request, response);
        } finally {
            MDC.remove(MDC_KEY);
        }
    }

    private static String sanitize(String incoming) {
        if (incoming == null || incoming.isEmpty() || incoming.length() > MAX_ID_CHARS) {
            return UUID.randomUUID().toString();
        }
        for (int i = 0; i < incoming.length(); i++) {
            char c = incoming.charAt(i);
            boolean idChar =
                    (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '-' || c == '_';
            if (!idChar) {
                return UUID.randomUUID().toString();
            }
        }
        return incoming;
    }
}
