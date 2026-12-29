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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.platform.controlplane.config.ErrorContractHandlers;
import com.lightningpom.platform.controlplane.observation.ControlPlaneMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import java.io.IOException;
import java.net.URI;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** The signed-token half of the internal door: claims, rotation, legacy mode, peer keys and rate limits. */
class InternalServiceSignedDoorTest {

    private static final String SECRET = "shared-secret";
    private static final String CALLER = "identity-access";
    private static final String TARGET = "access-gateway";

    private final ErrorContractHandlers errors = new ErrorContractHandlers();

    @Test
    void aSignedRequestFromAPeerPassesAndRecordsItsCaller() throws Exception {
        InternalDoorPolicy policy = new InternalDoorPolicy(SECRET, null, TARGET, true, Map.of(), 0);
        InternalServiceTokenFilter filter =
                new InternalServiceTokenFilter(policy, errors, ControlPlaneMetrics.unrecorded());
        MockHttpServletRequest request = signedRequest("POST", "/internal/x", null);

        AtomicBoolean reached = new AtomicBoolean();
        filter.doFilter(request, new MockHttpServletResponse(), chainTo(reached));

        assertTrue(reached.get());
        assertEquals(CALLER, request.getAttribute(InternalServiceTokenFilter.CALLER_ATTRIBUTE));
    }

    @Test
    void aSignedRequestForAnotherRouteOrAudienceIsRefused() throws Exception {
        InternalDoorPolicy policy = new InternalDoorPolicy(SECRET, null, TARGET, true, Map.of(), 0);
        InternalServiceTokenFilter filter =
                new InternalServiceTokenFilter(policy, errors, ControlPlaneMetrics.unrecorded());

        MockHttpServletRequest wrongRoute = new MockHttpServletRequest("POST", "/internal/other");
        wrongRoute.addHeader(
                InternalServiceTokenFilter.HEADER, signedHeader(SECRET, CALLER, TARGET, "POST /internal/x"));
        assertFalse(reaches(filter, wrongRoute));
        assertFalse(reaches(
                filter, requestWithHeader(signedHeader(SECRET, CALLER, "asset-operations", "POST /internal/x"))));

        InternalServiceTokenFilter otherService = new InternalServiceTokenFilter(
                new InternalDoorPolicy(SECRET, null, "asset-operations", true, Map.of(), 0),
                errors,
                ControlPlaneMetrics.unrecorded());
        assertFalse(reaches(otherService, signedRequest("POST", "/internal/x", null)));
    }

    @Test
    void signedOnlyRefusesTheLegacyStaticTokenWhileDefaultAcceptsBoth() throws Exception {
        InternalServiceTokenFilter strict = new InternalServiceTokenFilter(
                new InternalDoorPolicy(SECRET, null, TARGET, true, Map.of(), 0),
                errors,
                ControlPlaneMetrics.unrecorded());
        assertFalse(reaches(strict, legacyRequest(SECRET)));
        assertTrue(reaches(strict, signedRequest("POST", "/internal/x", null)));

        InternalServiceTokenFilter migrating = new InternalServiceTokenFilter(
                new InternalDoorPolicy(SECRET, null, TARGET, false, Map.of(), 0),
                errors,
                ControlPlaneMetrics.unrecorded());
        assertTrue(reaches(migrating, legacyRequest(SECRET)));
        assertTrue(reaches(migrating, signedRequest("POST", "/internal/x", null)));
    }

    @Test
    void aRotationKeyIsAcceptedAndAnUnknownIssuerIsRejectedInPeerKeyMode() throws Exception {
        InternalServiceTokenFilter rotatable = new InternalServiceTokenFilter(
                new InternalDoorPolicy("new-secret", "old-secret", TARGET, true, Map.of(), 0),
                errors,
                ControlPlaneMetrics.unrecorded());
        assertFalse(reaches(rotatable, legacyRequest("not-used")));
        MockHttpServletRequest oldSigned = signedRequest("POST", "/internal/x", "old-secret");
        assertTrue(reaches(rotatable, oldSigned));

        InternalServiceTokenFilter perCaller = new InternalServiceTokenFilter(
                new InternalDoorPolicy(null, null, TARGET, true, Map.of(CALLER, "identity-own-key"), 0),
                errors,
                ControlPlaneMetrics.unrecorded());
        assertTrue(reaches(perCaller, signedRequest("POST", "/internal/x", "identity-own-key")));
        assertFalse(reaches(perCaller, signedRequest("POST", "/internal/x", SECRET)));
        assertFalse(reaches(
                perCaller,
                requestWithHeader(signedHeader("identity-own-key", "unknown-peer", TARGET, "POST /internal/x"))));
    }

    @Test
    void exceedingThePerCallerRateCeilingAnswersWithTheRateLimitedContract() throws Exception {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ControlPlaneMetrics metrics = new ControlPlaneMetrics(registry);
        InternalServiceTokenFilter filter = new InternalServiceTokenFilter(
                new InternalDoorPolicy(SECRET, null, TARGET, true, Map.of(), 2), errors, metrics);
        MockHttpServletResponse response = new MockHttpServletResponse();

        assertTrue(reaches(filter, signedRequest("POST", "/internal/x", null)));
        assertTrue(reaches(filter, signedRequest("POST", "/internal/x", null)));
        requestThrough(filter, signedRequest("POST", "/internal/x", null), response);

        assertEquals(429, response.getStatus());
        assertTrue(response.getContentAsString().contains("RATE_LIMITED"));
        assertEquals(
                1.0,
                registry.get(ControlPlaneMetrics.INTERNAL_RATE_LIMITED)
                        .counter()
                        .count());
    }

    @Test
    void autoConfigurationBuildsTheSignerAndDoorFromDeploymentProperties() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(InternalServiceSecurityConfiguration.class))
                .withPropertyValues(
                        "spring.application.name=lightningpom-access-gateway",
                        "lightningpom.internal.token=shared-secret",
                        "lightningpom.internal.signed-only=true",
                        "lightningpom.internal.rate-limit-per-minute=99",
                        "lightningpom.internal.peer-tokens=identity-access=own-secret")
                .run(context -> {
                    InternalServiceAuth auth = context.getBean(InternalServiceAuth.class);
                    assertTrue(auth.enabled());
                    assertEquals("access-gateway", auth.issuer());
                    assertTrue(auth.signedOnly());
                    String header = auth.headerValue("POST", "/internal/x", URI.create("http://127.0.0.1:18082"));
                    assertTrue(header.startsWith("v1."));
                    context.getBean(InternalServiceTokenFilter.class);
                });
    }

    private MockHttpServletRequest signedRequest(String method, String path, String key) {
        String actual = key == null ? SECRET : key;
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        request.addHeader(InternalServiceTokenFilter.HEADER, signedHeader(actual, CALLER, TARGET, method + " " + path));
        return request;
    }

    private static String signedHeader(String key, String issuer, String audience, String scope) {
        java.time.Instant now = java.time.Instant.now();
        return InternalServiceTokens.issue(
                key,
                new InternalServiceTokens.Claims(
                        issuer, audience, scope, now, now.plus(InternalServiceTokens.DEFAULT_TTL)));
    }

    private static MockHttpServletRequest requestWithHeader(String header) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/internal/x");
        request.addHeader(InternalServiceTokenFilter.HEADER, header);
        return request;
    }

    private static MockHttpServletRequest legacyRequest(String token) {
        return requestWithHeader(token);
    }

    private boolean reaches(InternalServiceTokenFilter filter, MockHttpServletRequest request) throws Exception {
        AtomicBoolean reached = new AtomicBoolean();
        filter.doFilter(request, new MockHttpServletResponse(), chainTo(reached));
        return reached.get();
    }

    private void requestThrough(
            InternalServiceTokenFilter filter, MockHttpServletRequest request, MockHttpServletResponse response)
            throws Exception {
        filter.doFilter(request, response, chainTo(new AtomicBoolean()));
    }

    private static FilterChain chainTo(AtomicBoolean reached) {
        return new FilterChain() {
            @Override
            public void doFilter(ServletRequest request, ServletResponse response)
                    throws IOException, ServletException {
                reached.set(true);
            }
        };
    }
}
