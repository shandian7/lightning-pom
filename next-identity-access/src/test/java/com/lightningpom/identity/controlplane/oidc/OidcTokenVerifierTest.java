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

import com.lightningpom.identity.core.identity.OidcIdentity;
import com.lightningpom.identity.tck.support.OidcTestProvider;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OidcTokenVerifierTest {

    private static final String NONCE = "nonce-this-browser-started";
    private static final String CLIENT = "client-1";

    private OidcTestProvider provider;
    private OidcProviderClient client;
    private OidcTokenVerifier verifier;

    @BeforeEach
    void start() {
        provider = OidcTestProvider.start();
        OidcSettings settings = new OidcSettings(
                provider.issuer(), CLIENT, "secret", provider.issuer() + "/callback", "SSO", "openid profile email");
        client = new OidcProviderClient(settings);
        verifier = new OidcTokenVerifier(settings, client);
    }

    @AfterEach
    void stop() {
        provider.close();
    }

    @Test
    void aProperTokenYieldsTheClaimsThisDeliveryBindsOn() {
        String token = provider.idToken(NONCE, "subject-alice", "alice", "alice@example.test", true, CLIENT);

        OidcIdentity identity = verifier.verify(token, NONCE, Instant.now());

        assertEquals(provider.issuer(), identity.issuer());
        assertEquals("subject-alice", identity.subject());
        assertEquals("alice", identity.preferredUsername());
        assertEquals("alice@example.test", identity.email());
        assertTrue(identity.emailVerified());
    }

    @Test
    void anotherIssuerIsRefusedEvenWhenTheSignatureIsGood() {
        String token = provider.tokenWithClaimOverrides(
                NONCE, "subject-alice", CLIENT, "https://evil.example.test", "sub", "subject-alice");

        OidcProtocolException refused =
                assertThrows(OidcProtocolException.class, () -> verifier.verify(token, NONCE, Instant.now()));
        assertTrue(refused.getMessage().contains("issuer"), refused.getMessage());
    }

    @Test
    void anotherAudienceIsRefused() {
        String token = provider.tokenWithClaimOverrides(
                NONCE, "subject-alice", CLIENT, provider.issuer(), "aud", "another-client");

        OidcProtocolException refused =
                assertThrows(OidcProtocolException.class, () -> verifier.verify(token, NONCE, Instant.now()));
        assertTrue(refused.getMessage().contains("audience"), refused.getMessage());
    }

    @Test
    void aMismatchedNonceIsRefused() {
        String token = provider.idToken(NONCE, "subject-alice", "alice", null, false, CLIENT);

        OidcProtocolException refused =
                assertThrows(OidcProtocolException.class, () -> verifier.verify(token, "another-nonce", Instant.now()));
        assertTrue(refused.getMessage().contains("nonce"), refused.getMessage());
    }

    @Test
    void anExpiredTokenIsRefused() {
        Instant now = Instant.now();
        String token =
                provider.mintWithTimes(NONCE, "subject-alice", CLIENT, now.minusSeconds(600), now.minusSeconds(300));

        OidcProtocolException refused =
                assertThrows(OidcProtocolException.class, () -> verifier.verify(token, NONCE, now));
        assertTrue(refused.getMessage().contains("expired"), refused.getMessage());
    }

    @Test
    void aTokenIssuedInTheFutureIsRefused() {
        Instant now = Instant.now();
        String token =
                provider.mintWithTimes(NONCE, "subject-alice", CLIENT, now.plusSeconds(300), now.plusSeconds(600));

        OidcProtocolException refused =
                assertThrows(OidcProtocolException.class, () -> verifier.verify(token, NONCE, now));
        assertTrue(refused.getMessage().contains("future"), refused.getMessage());
    }

    @Test
    void algNoneAndHmacAreRefusedBeforeAnySignatureWork() {
        String none = provider.tokenWithHeader("{\"alg\":\"none\"}", "{\"sub\":\"subject-alice\"}");
        String hmac = provider.tokenWithHeader("{\"alg\":\"HS256\",\"kid\":\"kid-1\"}", "{\"sub\":\"subject-alice\"}");

        assertThrows(OidcProtocolException.class, () -> verifier.verify(none, NONCE, Instant.now()));
        assertThrows(OidcProtocolException.class, () -> verifier.verify(hmac, NONCE, Instant.now()));
    }

    @Test
    void aKnownKidWithABadSignatureIsRefused() {
        String token = provider.tokenSignedWithWrongKey(NONCE, "subject-alice", CLIENT);

        OidcProtocolException refused =
                assertThrows(OidcProtocolException.class, () -> verifier.verify(token, NONCE, Instant.now()));
        assertTrue(refused.getMessage().contains("signature"), refused.getMessage());
    }

    @Test
    void anUnknownKidRefreshesTheKeysOnceAndThenAcceptsTheRotatedToken() {
        client.signingKeys(false);
        provider.rotateToSecondKey();
        String token = provider.idTokenSignedWithSecondKey(NONCE, "subject-alice", CLIENT);

        OidcIdentity identity = verifier.verify(token, NONCE, Instant.now());

        assertEquals("subject-alice", identity.subject());
        assertTrue(provider.jwksHits() >= 2, "the unknown kid paid for one refresh: " + provider.jwksHits());
    }

    @Test
    void severalAudiencesNeedAnAzpNamingThisClient() {
        String noAzp = provider.tokenWithClaimOverrides(
                NONCE, "subject-alice", CLIENT, provider.issuer(), "aud", List.of(CLIENT, "other-client"));
        OidcProtocolException missing =
                assertThrows(OidcProtocolException.class, () -> verifier.verify(noAzp, NONCE, Instant.now()));
        assertTrue(missing.getMessage().contains("azp"), missing.getMessage());

        String wrongAzp = provider.tokenWithClaimOverrides(
                NONCE, "subject-alice", CLIENT, provider.issuer(), "azp", "other-client");
        OidcProtocolException mismatch =
                assertThrows(OidcProtocolException.class, () -> verifier.verify(wrongAzp, NONCE, Instant.now()));
        assertTrue(mismatch.getMessage().contains("azp"), mismatch.getMessage());
    }

    @Test
    void aTokenThatIsNotValidYetIsRefused() {
        String token = provider.tokenWithClaimOverrides(
                NONCE,
                "subject-alice",
                CLIENT,
                provider.issuer(),
                "nbf",
                Instant.now().plusSeconds(300).getEpochSecond());

        OidcProtocolException refused =
                assertThrows(OidcProtocolException.class, () -> verifier.verify(token, NONCE, Instant.now()));
        assertTrue(refused.getMessage().contains("not valid yet"), refused.getMessage());
    }

    @Test
    void aCriticalHeaderIsRefusedBeforeTheSignature() {
        String token = provider.tokenWithHeader(
                "{\"alg\":\"RS256\",\"kid\":\"kid-1\",\"crit\":[\"exp\"]}", "{\"sub\":\"subject-alice\"}");

        OidcProtocolException refused =
                assertThrows(OidcProtocolException.class, () -> verifier.verify(token, NONCE, Instant.now()));
        assertTrue(refused.getMessage().contains("critical"), refused.getMessage());
    }

    @Test
    void aSubjectLongerThanTheBindingColumnIsRefused() {
        String token = provider.tokenWithClaimOverrides(
                NONCE,
                "subject-alice",
                CLIENT,
                provider.issuer(),
                "sub",
                "s".repeat(OidcIdentity.MAX_IDENTIFIER_CHARS + 1));

        OidcProtocolException refused =
                assertThrows(OidcProtocolException.class, () -> verifier.verify(token, NONCE, Instant.now()));
        assertTrue(refused.getMessage().contains("subject"), refused.getMessage());
    }

    @Test
    void aNonBooleanEmailVerificationClaimIsRefused() {
        String token = provider.tokenWithClaimOverrides(
                NONCE, "subject-alice", CLIENT, provider.issuer(), "email_verified", "true");

        OidcProtocolException refused =
                assertThrows(OidcProtocolException.class, () -> verifier.verify(token, NONCE, Instant.now()));
        assertTrue(refused.getMessage().contains("email_verified"), refused.getMessage());
    }
}
