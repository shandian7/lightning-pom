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
package com.lightningpom.identity.controlplane.oidc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.Test;

class OidcFlowTest {

    @Test
    void thePkceChallengeIsTheRfc7636Vector() {
        assertEquals(
                "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
                OidcFlow.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"));
    }

    @Test
    void aFlowMintsThreeIndependentValuesAndExpires() {
        Instant now = Instant.parse("2026-11-12T10:00:00Z");
        OidcFlow.Pending pending = OidcFlow.start(now);

        assertEquals(43, pending.state().length(), "32 bytes base64url without padding");
        assertEquals(43, pending.nonce().length());
        assertEquals(43, pending.codeVerifier().length(), "a PKCE verifier is 43-128 characters");
        assertFalse(pending.state().equals(pending.nonce()));
        assertFalse(pending.nonce().equals(pending.codeVerifier()));
        assertFalse(pending.expired(now.plusSeconds(60)));
        assertTrue(pending.expired(now.plusSeconds(601)), "ten minutes is the whole lifetime");
    }

    @Test
    void theAuthorizationUrlCarriesEveryParameterOnce() {
        OidcSettings settings = new OidcSettings(
                "https://id.example.test",
                "client-1",
                "secret",
                "https://console.example.test/api/v1/oidc/callback",
                "SSO",
                "openid profile email");
        OidcProviderMetadata metadata = new OidcProviderMetadata(
                settings.issuer(),
                URI.create("https://id.example.test/authorize"),
                URI.create("https://id.example.test/token"),
                URI.create("https://id.example.test/jwks"),
                Set.of("client_secret_basic"));
        OidcFlow.Pending pending = OidcFlow.start(Instant.parse("2026-11-12T10:00:00Z"));

        String url = OidcFlow.authorizationUrl(metadata, settings, pending);

        assertTrue(url.startsWith("https://id.example.test/authorize?"), url);
        assertTrue(url.contains("response_type=code"), url);
        assertTrue(url.contains("client_id=client-1"), url);
        assertTrue(url.contains("state=" + pending.state()), url);
        assertTrue(url.contains("nonce=" + pending.nonce()), url);
        assertTrue(url.contains("code_challenge_method=S256"), url);
        assertTrue(url.contains("scope=openid%20profile%20email"), url);
        assertTrue(url.contains("redirect_uri=https://console.example.test/api/v1/oidc/callback"), url);
    }

    @Test
    void matchingIsExactAndNullSafe() {
        assertTrue(OidcFlow.matches("abc", "abc"));
        assertFalse(OidcFlow.matches("abc", "abd"));
        assertFalse(OidcFlow.matches(null, "abc"));
        assertFalse(OidcFlow.matches("abc", null));
    }
}
