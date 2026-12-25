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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.identity.tck.support.OidcTestProvider;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OidcProviderClientTest {

    private OidcTestProvider provider;
    private OidcSettings settings;
    private OidcProviderClient client;

    @BeforeEach
    void start() {
        provider = OidcTestProvider.start();
        settings = new OidcSettings(
                provider.issuer(),
                "client-1",
                "secret",
                provider.issuer() + "/callback",
                "SSO",
                "openid profile email");
        client = new OidcProviderClient(settings);
    }

    @AfterEach
    void stop() {
        provider.close();
    }

    @Test
    void discoveryIsReadOnceAndTheIssuerMustMatch() {
        OidcProviderMetadata first = client.metadata();
        OidcProviderMetadata second = client.metadata();

        assertEquals(first, second);
        assertEquals(provider.issuer(), first.issuer());
        assertEquals(1, provider.discoveryHits(), "the cache is the point of reading it twice");
        assertTrue(first.tokenEndpointAuthMethods().contains("client_secret_basic"));
    }

    @Test
    void theTokenExchangeCarriesPkceAndUsesBasicClientAuthentication() {
        String expected = provider.idToken("nonce", "subject-alice", "alice", null, false, "client-1");
        provider.nextToken(expected);

        String token = client.exchangeCode("the-code", "the-verifier");

        assertEquals(expected, token);
        String form = URLDecoder.decode(provider.lastForm(), StandardCharsets.UTF_8);
        assertTrue(form.contains("grant_type=authorization_code"), form);
        assertTrue(form.contains("code=the-code"), form);
        assertTrue(form.contains("code_verifier=the-verifier"), form);
        assertTrue(form.contains("client_id=client-1"), form);
        assertTrue(form.contains("redirect_uri=" + provider.issuer() + "/callback"), form);
        assertTrue(provider.lastAuthorization().startsWith("Basic "), "a secret is not sent in the form");
        String pair = new String(
                Base64.getDecoder().decode(provider.lastAuthorization().substring("Basic ".length())),
                StandardCharsets.UTF_8);
        assertEquals("client-1:secret", pair);
    }

    @Test
    void aRefusedCodeIsAnErrorRatherThanAnEmptyToken() {
        assertThrows(OidcProtocolException.class, () -> client.exchangeCode("bad-code", "the-verifier"));
    }

    @Test
    void signingKeysAreCachedUntilAForcedRefresh() {
        client.signingKeys(false);
        client.signingKeys(false);
        assertEquals(1, provider.jwksHits());

        client.signingKeys(true);
        assertEquals(2, provider.jwksHits());
    }

    @Test
    void aNonHttpsIssuerNeverReachesTheWire() {
        OidcSettings plain = new OidcSettings(
                "http://id.example.test", "client-1", null, "http://console.example.test/callback", "SSO", "openid");
        OidcProtocolException refused =
                assertThrows(OidcProtocolException.class, () -> new OidcProviderClient(plain).metadata());
        assertTrue(refused.getMessage().contains("non-HTTPS"), refused.getMessage());
    }

    @Test
    void settingsRefuseNonLoopbackHttpAndAcceptLoopback() {
        assertTrue(new OidcSettings(
                        "http://127.0.0.1:8080", "client-1", null, "http://127.0.0.1:8080/callback", "SSO", "openid")
                .enabled());
        assertTrue(!new OidcSettings(
                        "http://id.example.test",
                        "client-1",
                        null,
                        "https://console.example.test/callback",
                        "SSO",
                        "openid")
                .enabled());
    }
}
