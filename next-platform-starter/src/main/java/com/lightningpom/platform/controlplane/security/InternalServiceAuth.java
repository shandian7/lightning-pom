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

import com.lightningpom.core.port.InternalRequestSigner;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import org.springframework.core.env.Environment;

/**
 * Signs every outbound internal call with a short-lived token bound to this service, the target service
 * and the exact request.
 *
 * <p>When the deployment has no internal key the door is open (standalone/test posture) and this object is
 * inert. If a target origin matches none of the configured peers, the deployment is misconfigured: with
 * {@code signed-only} on the call fails closed; otherwise the legacy static token is sent so a rolling
 * upgrade or a test harness with a raw URL keeps working while signed tokens are rolled out.
 */
public final class InternalServiceAuth implements InternalRequestSigner {

    public static final String CONNECT_TIMEOUT_PROPERTY = "lightningpom.internal.connect-timeout-millis";
    public static final String REQUEST_TIMEOUT_PROPERTY = "lightningpom.internal.request-timeout-millis";
    private static final long DEFAULT_CONNECT_TIMEOUT_MILLIS = 5_000;
    private static final long DEFAULT_REQUEST_TIMEOUT_MILLIS = 300_000;

    private final String token;
    private final String issuer;
    private final InternalServiceAudiences audiences;
    private final boolean signedOnly;
    private final Duration connectTimeout;
    private final Duration requestTimeout;
    private final Clock clock;

    public InternalServiceAuth(
            String token,
            String applicationName,
            InternalServiceAudiences audiences,
            boolean signedOnly,
            Duration connectTimeout,
            Duration requestTimeout) {
        this(token, applicationName, audiences, signedOnly, connectTimeout, requestTimeout, Clock.systemUTC());
    }

    InternalServiceAuth(
            String token,
            String applicationName,
            InternalServiceAudiences audiences,
            boolean signedOnly,
            Duration connectTimeout,
            Duration requestTimeout,
            Clock clock) {
        this.token = token == null || token.isBlank() ? null : token;
        this.issuer = issuerName(applicationName);
        this.audiences = audiences;
        this.signedOnly = signedOnly;
        this.connectTimeout = nonNegative(connectTimeout, CONNECT_TIMEOUT_PROPERTY);
        this.requestTimeout = nonNegative(requestTimeout, REQUEST_TIMEOUT_PROPERTY);
        this.clock = clock;
    }

    public static InternalServiceAuth fromEnvironment(Environment environment) {
        String token = environment.getProperty("lightningpom.internal.token", "");
        String applicationName = environment.getProperty("spring.application.name", "");
        boolean signedOnly =
                Boolean.parseBoolean(environment.getProperty(InternalDoorPolicy.SIGNED_ONLY_PROPERTY, "false"));
        long connectMillis = longProperty(
                environment.getProperty(CONNECT_TIMEOUT_PROPERTY),
                DEFAULT_CONNECT_TIMEOUT_MILLIS,
                CONNECT_TIMEOUT_PROPERTY);
        long requestMillis = longProperty(
                environment.getProperty(REQUEST_TIMEOUT_PROPERTY),
                DEFAULT_REQUEST_TIMEOUT_MILLIS,
                REQUEST_TIMEOUT_PROPERTY);
        return new InternalServiceAuth(
                token,
                applicationName,
                InternalServiceAudiences.from(environment),
                signedOnly,
                Duration.ofMillis(connectMillis),
                Duration.ofMillis(requestMillis));
    }

    /** True when a signing key is configured; a blank token leaves the internal door open. */
    public boolean enabled() {
        return token != null;
    }

    public String issuer() {
        return issuer;
    }

    public boolean signedOnly() {
        return signedOnly;
    }

    public Duration connectTimeout() {
        return connectTimeout;
    }

    public Duration requestTimeout() {
        return requestTimeout;
    }

    /**
     * The value of the service-token header for one call, or null when no key is configured. The scope is
     * {@code METHOD /path}, the same shape the server derives from the servlet request.
     */
    @Override
    public String headerValue(String method, String path, URI target) {
        if (!enabled()) {
            return null;
        }
        String audience = audiences.audienceFor(target);
        if (audience == null) {
            if (signedOnly) {
                throw new IllegalStateException("the internal call target is not a configured peer: " + target);
            }
            return token;
        }
        Instant now = clock.instant();
        InternalServiceTokens.Claims claims = new InternalServiceTokens.Claims(
                issuer, audience, scope(method, path), now, now.plus(InternalServiceTokens.DEFAULT_TTL));
        return InternalServiceTokens.issue(token, claims);
    }

    private static String issuerName(String applicationName) {
        String name = InternalServiceTokens.normalizeServiceName(applicationName);
        return name.isBlank() ? "unknown-service" : name;
    }

    private static String scope(String method, String path) {
        String verb = method == null || method.isBlank() ? "GET" : method.toUpperCase(Locale.ROOT);
        String target = path == null || path.isBlank() ? "/" : path;
        if (target.length() > 2_048) {
            throw new IllegalArgumentException("internal call path is too long to scope");
        }
        return verb + " " + target;
    }

    private static long longProperty(String raw, long fallback, String name) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException malformed) {
            throw new IllegalArgumentException(name + " must be an integer", malformed);
        }
    }

    private static Duration nonNegative(Duration value, String name) {
        if (value == null || value.isNegative()) {
            throw new IllegalArgumentException(name + " must be zero or positive");
        }
        return value;
    }
}
