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

import com.lightningpom.core.security.Digests;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * The browser-bound half of an authorization-code flow: state, nonce, PKCE, and the URL that carries them.
 *
 * <p>All three values are minted here and kept in the HTTP session, which is the one place a callback can be
 * recognised as belonging to the sign-in this browser started. The session cookie is {@code SameSite=lax}, so the
 * provider's top-level redirect back carries it; a cross-site POST would not, which is the property that lets the
 * flow rely on the cookie without adding a second credential to the URL.
 *
 * <p>The state is consumed once and expires after ten minutes. Both checks happen before the code is redeemed, so
 * a replayed callback cannot spend a second code even if the provider would accept it.
 */
public final class OidcFlow {

    /** The one pending flow a browser may have. Starting another replaces it rather than growing a list. */
    public static final String ATTRIBUTE = "lightningpom.oidc.flow";

    private static final Duration TTL = Duration.ofMinutes(10);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();

    private OidcFlow() {}

    public static Pending start(Instant now) {
        return new Pending(token(), token(), token(), now);
    }

    public static String authorizationUrl(OidcProviderMetadata metadata, OidcSettings settings, Pending pending) {
        return UriComponentsBuilder.fromUri(metadata.authorizationEndpoint())
                .queryParam("response_type", "code")
                .queryParam("client_id", settings.clientId())
                .queryParam("redirect_uri", settings.redirectUri())
                .queryParam("scope", String.join(" ", settings.scopeList()))
                .queryParam("state", pending.state())
                .queryParam("nonce", pending.nonce())
                .queryParam("code_challenge", challenge(pending.codeVerifier()))
                .queryParam("code_challenge_method", "S256")
                .build()
                .encode()
                .toUriString();
    }

    public static boolean matches(String expected, String actual) {
        if (expected == null || actual == null) {
            return false;
        }
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8), actual.getBytes(StandardCharsets.UTF_8));
    }

    static String challenge(String verifier) {
        byte[] digest = Digests.sha256(verifier.getBytes(StandardCharsets.US_ASCII));
        return ENCODER.encodeToString(digest);
    }

    private static String token() {
        byte[] value = new byte[32];
        RANDOM.nextBytes(value);
        return ENCODER.encodeToString(value);
    }

    /**
     * One sign-in in progress. The code verifier is the PKCE secret; it never leaves the session and is never
     * logged, and it is sent only to the token endpoint that redeems the code.
     *
     * <p>Serializable because it is a session attribute, and the cluster delivery's shared session store
     * serializes every attribute value: a cluster start that enabled OIDC without this would fail on the
     * first authorization redirect rather than at the callback.
     */
    public record Pending(String state, String nonce, String codeVerifier, Instant createdAt) implements Serializable {

        public boolean expired(Instant now) {
            return createdAt.plus(TTL).isBefore(now);
        }
    }
}
