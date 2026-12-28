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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class InternalServiceTokensTest {

    private static final String KEY = "shared-signing-key";
    private static final Instant NOW = Instant.parse("2026-12-28T12:00:00Z");

    @Test
    void aFreshTokenVerifiesAgainstTheSameAudienceAndScope() {
        String token = issue("identity-access", "access-gateway", "POST /internal/x", NOW, NOW.plusSeconds(120));
        InternalServiceTokens.Verification verification = InternalServiceTokens.verify(
                token, List.of(KEY), "access-gateway", "POST /internal/x", NOW.plusSeconds(30));
        assertTrue(verification.accepted());
        assertEquals("identity-access", verification.issuer());
    }

    @Test
    void aTokenForAnotherAudienceOrRouteIsRefused() {
        String token = issue("identity-access", "access-gateway", "POST /internal/x", NOW, NOW.plusSeconds(120));
        assertEquals(
                InternalServiceTokens.Rejection.AUDIENCE,
                InternalServiceTokens.verify(token, List.of(KEY), "asset-operations", "POST /internal/x", NOW)
                        .rejection());
        assertEquals(
                InternalServiceTokens.Rejection.SCOPE,
                InternalServiceTokens.verify(token, List.of(KEY), "access-gateway", "GET /internal/x", NOW)
                        .rejection());
    }

    @Test
    void aTamperedTokenOrAnotherKeyIsRefused() {
        String token = issue("identity-access", "access-gateway", "POST /internal/x", NOW, NOW.plusSeconds(120));
        assertEquals(
                InternalServiceTokens.Rejection.SIGNATURE,
                InternalServiceTokens.verify(token, List.of("another-key"), "access-gateway", "POST /internal/x", NOW)
                        .rejection());
        String tampered = token.substring(0, token.length() - 2) + "AA";
        assertFalse(InternalServiceTokens.verify(tampered, List.of(KEY), "access-gateway", "POST /internal/x", NOW)
                .accepted());
    }

    @Test
    void expiredNotYetValidAndOverlongLifetimesAreRefused() {
        String expired = issue("identity-access", "access-gateway", "POST /internal/x", NOW.minusSeconds(120), NOW);
        assertEquals(
                InternalServiceTokens.Rejection.EXPIRED,
                InternalServiceTokens.verify(expired, List.of(KEY), "access-gateway", "POST /internal/x", NOW)
                        .rejection());
        String future = issue(
                "identity-access", "access-gateway", "POST /internal/x", NOW.plusSeconds(120), NOW.plusSeconds(200));
        assertEquals(
                InternalServiceTokens.Rejection.NOT_YET_VALID,
                InternalServiceTokens.verify(future, List.of(KEY), "access-gateway", "POST /internal/x", NOW)
                        .rejection());
        String longLived = issue("identity-access", "access-gateway", "POST /internal/x", NOW, NOW.plusSeconds(360));
        assertEquals(
                InternalServiceTokens.Rejection.TTL_TOO_LONG,
                InternalServiceTokens.verify(longLived, List.of(KEY), "access-gateway", "POST /internal/x", NOW)
                        .rejection());
    }

    @Test
    void aPreviousKeyAcceptsTokensDuringRotation() {
        String old =
                issue("identity-access", "access-gateway", "POST /internal/x", NOW, NOW.plusSeconds(120), "old-secret");
        InternalServiceTokens.Verification verification = InternalServiceTokens.verify(
                old, List.of("new-secret", "old-secret"), "access-gateway", "POST /internal/x", NOW);
        assertTrue(verification.accepted());
    }

    @Test
    void malformedInputAndUnknownIssuersAreRefused() {
        assertTrue(InternalServiceTokens.verify("not-a-token", List.of(KEY), "access-gateway", "POST /x", NOW)
                        .rejection()
                == InternalServiceTokens.Rejection.MALFORMED);
        assertNull(InternalServiceTokens.unverifiedIssuer("v1.broken"));
        String badIssuer = issue("Bad Issuer", "access-gateway", "POST /internal/x", NOW, NOW.plusSeconds(120));
        assertEquals(
                InternalServiceTokens.Rejection.ISSUER,
                InternalServiceTokens.verify(badIssuer, List.of(KEY), "access-gateway", "POST /internal/x", NOW)
                        .rejection());
        assertFalse(InternalServiceTokens.looksSigned("shared-secret"));
    }

    @Test
    void serviceNamesStripTheSpringPrefix() {
        assertEquals("identity-access", InternalServiceTokens.normalizeServiceName("lightningpom-identity-access"));
        assertEquals("access-gateway", InternalServiceTokens.normalizeServiceName("access-gateway"));
        assertEquals("", InternalServiceTokens.normalizeServiceName(" "));
    }

    @Test
    void audiencesResolveDefaultsOverridesLoopbackAliasesAndWebSockets() {
        InternalServiceAudiences defaults =
                InternalServiceAudiences.from(new org.springframework.mock.env.MockEnvironment());
        assertEquals("identity-access", defaults.audienceFor(java.net.URI.create("http://127.0.0.1:18082")));
        assertEquals(
                "asset-operations", defaults.audienceFor(java.net.URI.create("http://localhost:18083/internal/x")));
        assertEquals(
                "access-gateway",
                defaults.audienceFor(java.net.URI.create("ws://127.0.0.1:18081/internal/docker-exec")));
        assertNull(defaults.audienceFor(java.net.URI.create("http://127.0.0.1:29999")));

        org.springframework.mock.env.MockEnvironment environment = new org.springframework.mock.env.MockEnvironment();
        environment.setProperty("lightningpom.remote.identity-access.url", "http://identity.internal:19082");
        InternalServiceAudiences configured = InternalServiceAudiences.from(environment);
        assertEquals("identity-access", configured.audienceFor(java.net.URI.create("http://identity.internal:19082")));
        assertEquals("identity-access", configured.audienceFor(java.net.URI.create("http://127.0.0.1:18082")));
    }

    private static String issue(String issuer, String audience, String scope, Instant iat, Instant exp) {
        return issue(issuer, audience, scope, iat, exp, KEY);
    }

    private static String issue(String issuer, String audience, String scope, Instant iat, Instant exp, String key) {
        return InternalServiceTokens.issue(key, new InternalServiceTokens.Claims(issuer, audience, scope, iat, exp));
    }
}
