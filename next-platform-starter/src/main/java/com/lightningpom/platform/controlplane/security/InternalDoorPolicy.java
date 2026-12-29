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

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.core.env.Environment;

/**
 * The server-side configuration of the {@code /internal/**} door: the current/previous signing keys, the
 * owning service's audience name, whether legacy static tokens are still accepted, the optional per-caller
 * key map, and the per-caller rate ceiling.
 */
public record InternalDoorPolicy(
        String token,
        String previousToken,
        String serviceName,
        boolean signedOnly,
        Map<String, String> peerTokens,
        int rateLimitPerMinute) {

    public static final String SIGNED_ONLY_PROPERTY = "lightningpom.internal.signed-only";
    public static final String PEER_TOKENS_PROPERTY = "lightningpom.internal.peer-tokens";
    public static final String RATE_LIMIT_PROPERTY = "lightningpom.internal.rate-limit-per-minute";
    public static final String SERVICE_NAME_PROPERTY = "lightningpom.internal.service-name";

    private static final int DEFAULT_RATE_LIMIT_PER_MINUTE = 12_000;

    public InternalDoorPolicy {
        token = blankToNull(token);
        previousToken = blankToNull(previousToken);
        serviceName = InternalServiceTokens.normalizeServiceName(serviceName);
        peerTokens = peerTokens == null ? Map.of() : Map.copyOf(peerTokens);
        if (rateLimitPerMinute < 0) {
            throw new IllegalArgumentException(RATE_LIMIT_PROPERTY + " cannot be negative");
        }
    }

    /** Reads the door policy from the same properties every control-plane service ships. */
    public static InternalDoorPolicy fromEnvironment(Environment environment) {
        String token = environment.getProperty("lightningpom.internal.token", "");
        String previous = environment.getProperty("lightningpom.internal.previous-token", "");
        String serviceName = environment.getProperty(SERVICE_NAME_PROPERTY);
        if (serviceName == null || serviceName.isBlank()) {
            serviceName = environment.getProperty("spring.application.name", "");
        }
        boolean signedOnly = Boolean.parseBoolean(environment.getProperty(SIGNED_ONLY_PROPERTY, "false"));
        Map<String, String> peers = parsePeerTokens(environment.getProperty(PEER_TOKENS_PROPERTY, ""));
        int rateLimit = parseRateLimit(
                environment.getProperty(RATE_LIMIT_PROPERTY, Integer.toString(DEFAULT_RATE_LIMIT_PER_MINUTE)));
        return new InternalDoorPolicy(token, previous, serviceName, signedOnly, peers, rateLimit);
    }

    /** True when the deployment asked for any door at all; a blank pair with no peers leaves it open. */
    public boolean gated() {
        return token != null || previousToken != null || !peerTokens.isEmpty();
    }

    /** Parses {@code service=secret,service=secret}; a half-formed pair fails startup rather than silently skipping. */
    static Map<String, String> parsePeerTokens(String raw) {
        if (raw == null || raw.isBlank()) {
            return Map.of();
        }
        Map<String, String> peers = new LinkedHashMap<>();
        for (String entry : raw.split(",")) {
            if (entry.isBlank()) {
                continue;
            }
            int separator = entry.indexOf('=');
            if (separator <= 0 || separator == entry.length() - 1) {
                throw new IllegalArgumentException(PEER_TOKENS_PROPERTY + " must be comma-separated name=secret pairs");
            }
            String name = InternalServiceTokens.normalizeServiceName(entry.substring(0, separator));
            String secret = entry.substring(separator + 1).trim();
            if (name.isBlank() || secret.isBlank()) {
                throw new IllegalArgumentException(PEER_TOKENS_PROPERTY + " must be comma-separated name=secret pairs");
            }
            peers.put(name, secret);
        }
        return Map.copyOf(peers);
    }

    private static int parseRateLimit(String raw) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException malformed) {
            throw new IllegalArgumentException(RATE_LIMIT_PROPERTY + " must be an integer", malformed);
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
