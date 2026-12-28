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

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import org.springframework.core.env.Environment;

/**
 * Maps an outbound internal-call target URL to the service that owns it, so the signing interceptor can
 * bind a token's {@code aud} without every client bean repeating its peer's name.
 *
 * <p>The eight control-plane services have fixed default ports and fixed {@code lightningpom.remote.*.url}
 * properties already read by the client configurations; this class reads the same properties from the
 * Environment and registers both the configured origin and the loopback default. Loopback spellings are
 * normalised ({@code localhost}/{@code 127.0.0.1}/::1) because callback URLs use {@code localhost} while
 * Compose hosts use service names.
 */
public final class InternalServiceAudiences {

    private static final Map<String, Integer> DEFAULT_PORTS = Map.of(
            "access-gateway", 18081,
            "identity-access", 18082,
            "asset-operations", 18083,
            "pipeline-build", 18084,
            "aigc", 18085,
            "observability", 18086,
            "system-config", 18087,
            "audit-service", 18088);

    private final Map<String, String> byOrigin;

    private InternalServiceAudiences(Map<String, String> byOrigin) {
        this.byOrigin = Map.copyOf(byOrigin);
    }

    /** Resolves the peer names from the deployment properties the clients already use. */
    public static InternalServiceAudiences from(Environment environment) {
        Map<String, String> urls = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> service : DEFAULT_PORTS.entrySet()) {
            String configured = environment.getProperty("lightningpom.remote." + service.getKey() + ".url");
            urls.put(
                    service.getKey(),
                    configured == null || configured.isBlank() ? "http://127.0.0.1:" + service.getValue() : configured);
        }
        return of(urls);
    }

    /** Builds a registry from a service-name to base-URL map; tests use this to stay independent of Spring. */
    public static InternalServiceAudiences of(Map<String, String> serviceUrls) {
        Map<String, String> origins = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : serviceUrls.entrySet()) {
            add(origins, entry.getKey(), entry.getValue());
            Integer defaultPort = DEFAULT_PORTS.get(entry.getKey());
            if (defaultPort != null) {
                add(origins, entry.getKey(), "http://127.0.0.1:" + defaultPort);
            }
        }
        return new InternalServiceAudiences(origins);
    }

    /** The owning service for one internal target, or null when the origin matches no known peer. */
    public String audienceFor(URI target) {
        String key = originKey(target);
        return key == null ? null : byOrigin.get(key);
    }

    private static void add(Map<String, String> origins, String service, String url) {
        String key = originKey(url);
        if (key != null) {
            origins.putIfAbsent(key, service);
        }
    }

    private static String originKey(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        try {
            return originKey(URI.create(url.trim()));
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }

    private static String originKey(URI uri) {
        if (uri == null || uri.getScheme() == null || uri.getHost() == null) {
            return null;
        }
        String scheme = normalizeScheme(uri.getScheme());
        int port = uri.getPort();
        if (port < 0) {
            port = "https".equals(scheme) ? 443 : "http".equals(scheme) ? 80 : -1;
        }
        if (port < 0) {
            return null;
        }
        return scheme + "://" + normalizedHost(uri.getHost()) + ":" + port;
    }

    private static String normalizeScheme(String raw) {
        String scheme = raw == null ? "" : raw.toLowerCase(Locale.ROOT);
        if (scheme.equals("ws")) {
            return "http";
        }
        if (scheme.equals("wss")) {
            return "https";
        }
        return scheme;
    }

    private static String normalizedHost(String host) {
        String lower = host.toLowerCase(Locale.ROOT);
        if (lower.equals("localhost") || lower.equals("::1") || lower.equals("[::1]")) {
            return "127.0.0.1";
        }
        return lower;
    }
}
