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

import com.lightningpom.identity.core.identity.OidcIdentity;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.Signature;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Verifies an ID Token and returns the claims this delivery binds on.
 *
 * <p>Only RS256 is accepted. The algorithm is read from the header and compared with a literal rather than with
 * the key's own metadata, because "take the algorithm the token names" is how the classic JWT confusion attacks
 * work. {@code none}, HMAC, and every other family are refused before a signature is attempted; {@code crit} is
 * refused because this client understands no critical extensions.
 *
 * <p>The claim checks are the OIDC code-flow set that matters to a client that never calls UserInfo: exact issuer,
 * audience contains this client (and {@code azp} when the audience has several values), the nonce this browser
 * started, and a bounded lifetime. The subject is the only claim allowed to become the binding key.
 */
public final class OidcTokenVerifier {

    private static final Duration CLOCK_LEEWAY = Duration.ofSeconds(60);

    private final OidcSettings settings;
    private final OidcProviderClient provider;
    private final JsonMapper json = JsonMapper.builder().build();

    public OidcTokenVerifier(OidcSettings settings, OidcProviderClient provider) {
        this.settings = settings;
        this.provider = provider;
    }

    public OidcIdentity verify(String idToken, String expectedNonce, Instant now) {
        if (idToken == null || idToken.isBlank()) {
            throw new OidcProtocolException("the token endpoint returned no ID Token");
        }
        String[] parts = idToken.split("\\.", -1);
        if (parts.length != 3) {
            throw new OidcProtocolException("the ID Token is not a three-part JWT");
        }

        JsonNode header = parse(parts[0], "header");
        JsonNode algorithm = header.get("alg");
        if (algorithm == null || !algorithm.isString() || !"RS256".equals(algorithm.asString())) {
            throw new OidcProtocolException("the ID Token does not use RS256");
        }
        if (header.get("crit") != null) {
            throw new OidcProtocolException("the ID Token uses a critical header this client does not implement");
        }

        JsonNode payload = parse(parts[1], "payload");
        String kid = header.get("kid") == null || !header.get("kid").isString()
                ? null
                : header.get("kid").asString();
        OidcProviderClient.SigningKey key = select(provider.signingKeys(false), kid);
        if (key == null && kid != null) {
            key = select(provider.signingKeys(true), kid);
        }
        if (key == null) {
            throw new OidcProtocolException("the ID Token names a key the issuer does not publish");
        }

        verifySignature(parts[0] + "." + parts[1], parts[2], key);

        requireIssuer(payload);
        requireAudience(payload);
        requireNonce(payload, expectedNonce);
        checkLifetime(payload, now);

        String subject = requiredString(payload, "sub");
        if (subject.length() > OidcIdentity.MAX_IDENTIFIER_CHARS) {
            throw new OidcProtocolException("the ID Token's subject is too long");
        }
        String preferredUsername = optionalString(payload, "preferred_username");
        String email = optionalString(payload, "email");
        boolean emailVerified = verifiedEmail(payload);
        return new OidcIdentity(settings.issuer(), subject, preferredUsername, email, emailVerified);
    }

    private void requireIssuer(JsonNode payload) {
        JsonNode issuer = payload.get("iss");
        if (issuer == null || !issuer.isString() || !settings.issuer().equals(issuer.asString())) {
            throw new OidcProtocolException("the ID Token's issuer is not the configured issuer");
        }
    }

    private void requireAudience(JsonNode payload) {
        JsonNode audience = payload.get("aud");
        if (audience == null) {
            throw new OidcProtocolException("the ID Token has no audience");
        }
        int count;
        boolean namesThisClient;
        if (audience.isString()) {
            count = 1;
            namesThisClient = settings.clientId().equals(audience.asString());
        } else if (audience.isArray()) {
            count = audience.size();
            namesThisClient = false;
            for (JsonNode value : audience) {
                if (value.isString() && settings.clientId().equals(value.asString())) {
                    namesThisClient = true;
                }
            }
        } else {
            throw new OidcProtocolException("the ID Token's audience is neither a string nor an array");
        }
        if (!namesThisClient) {
            throw new OidcProtocolException("the ID Token's audience does not name this client");
        }
        JsonNode authorizedParty = payload.get("azp");
        if (authorizedParty != null) {
            if (!authorizedParty.isString() || !settings.clientId().equals(authorizedParty.asString())) {
                throw new OidcProtocolException("the ID Token's azp is not this client");
            }
        } else if (count > 1) {
            throw new OidcProtocolException("the ID Token has several audiences and no azp");
        }
    }

    private void requireNonce(JsonNode payload, String expected) {
        JsonNode nonce = payload.get("nonce");
        if (nonce == null || !nonce.isString() || expected == null) {
            throw new OidcProtocolException("the ID Token has no nonce");
        }
        boolean equal = MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8), nonce.asString().getBytes(StandardCharsets.UTF_8));
        if (!equal) {
            throw new OidcProtocolException("the ID Token's nonce does not match this sign-in");
        }
    }

    private void checkLifetime(JsonNode payload, Instant now) {
        long nowSeconds = now.getEpochSecond();
        long leeway = CLOCK_LEEWAY.toSeconds();
        long expires = requiredNumber(payload, "exp");
        if (expires < nowSeconds - leeway) {
            throw new OidcProtocolException("the ID Token has expired");
        }
        long issued = requiredNumber(payload, "iat");
        if (issued > nowSeconds + leeway) {
            throw new OidcProtocolException("the ID Token was issued in the future");
        }
        JsonNode notBefore = payload.get("nbf");
        if (notBefore != null) {
            if (!notBefore.isNumber()) {
                throw new OidcProtocolException("the ID Token's nbf is not a number");
            }
            if (notBefore.longValue() > nowSeconds + leeway) {
                throw new OidcProtocolException("the ID Token is not valid yet");
            }
        }
    }

    private void verifySignature(String signed, String signaturePart, OidcProviderClient.SigningKey key) {
        try {
            Signature verifier = Signature.getInstance("SHA256withRSA");
            verifier.initVerify(key.publicKey());
            verifier.update(signed.getBytes(StandardCharsets.US_ASCII));
            if (!verifier.verify(Base64.getUrlDecoder().decode(signaturePart))) {
                throw new OidcProtocolException("the ID Token's signature does not verify");
            }
        } catch (GeneralSecurityException unusable) {
            throw new OidcProtocolException("the ID Token could not be verified with this JVM", unusable);
        }
    }

    private static OidcProviderClient.SigningKey select(List<OidcProviderClient.SigningKey> keys, String kid) {
        if (kid == null) {
            return keys.size() == 1 ? keys.getFirst() : null;
        }
        for (OidcProviderClient.SigningKey key : keys) {
            if (kid.equals(key.kid())) {
                return key;
            }
        }
        return null;
    }

    private JsonNode parse(String part, String what) {
        try {
            return json.readTree(Base64.getUrlDecoder().decode(part));
        } catch (IllegalArgumentException | JacksonException unreadable) {
            throw new OidcProtocolException("the ID Token's " + what + " is not base64url JSON", unreadable);
        }
    }

    private static String requiredString(JsonNode payload, String field) {
        JsonNode value = payload.get(field);
        if (value == null || !value.isString() || value.asString().isBlank()) {
            throw new OidcProtocolException("the ID Token has no " + field);
        }
        return value.asString();
    }

    private static String optionalString(JsonNode payload, String field) {
        JsonNode value = payload.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isString()) {
            throw new OidcProtocolException("the ID Token's " + field + " is not a string");
        }
        return value.asString().isBlank() ? null : value.asString();
    }

    private static boolean verifiedEmail(JsonNode payload) {
        JsonNode verified = payload.get("email_verified");
        if (verified == null || verified.isNull()) {
            return false;
        }
        if (!verified.isBoolean()) {
            throw new OidcProtocolException("the ID Token's email_verified is not a boolean");
        }
        return verified.booleanValue();
    }

    private static long requiredNumber(JsonNode payload, String field) {
        JsonNode value = payload.get(field);
        if (value == null || !value.isNumber()) {
            throw new OidcProtocolException("the ID Token has no numeric " + field);
        }
        return value.longValue();
    }
}
