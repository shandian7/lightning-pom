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
import java.security.Signature;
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

    private final OidcSettings settings;
    private final OidcProviderClient provider;
    private final JsonMapper json = JsonMapper.builder().build();
    private final OidcClaimChecks claims;

    public OidcTokenVerifier(OidcSettings settings, OidcProviderClient provider) {
        this.settings = settings;
        this.provider = provider;
        this.claims = new OidcClaimChecks(settings.issuer(), settings.clientId());
    }

    public OidcIdentity verify(String idToken, String expectedNonce, Instant now) {
        String[] parts = splitToken(idToken);
        JsonNode header = parse(parts[0], "header");
        requireRs256Header(header);
        JsonNode payload = parse(parts[1], "payload");
        OidcProviderClient.SigningKey key = signingKey(header);
        verifySignature(parts[0] + "." + parts[1], parts[2], key);
        claims.requireIssuer(payload);
        claims.requireAudience(payload);
        claims.requireNonce(payload, expectedNonce);
        claims.checkLifetime(payload, now);
        String subject = OidcClaimChecks.subjectOf(payload);
        String preferredUsername = OidcClaimChecks.optionalString(payload, "preferred_username");
        String email = OidcClaimChecks.optionalString(payload, "email");
        return new OidcIdentity(
                settings.issuer(), subject, preferredUsername, email, OidcClaimChecks.verifiedEmail(payload));
    }

    private static String[] splitToken(String idToken) {
        if (idToken == null || idToken.isBlank()) {
            throw new OidcProtocolException("the token endpoint returned no ID Token");
        }
        String[] parts = idToken.split("\\.", -1);
        if (parts.length != 3) {
            throw new OidcProtocolException("the ID Token is not a three-part JWT");
        }
        return parts;
    }

    private static void requireRs256Header(JsonNode header) {
        JsonNode algorithm = header.get("alg");
        if (algorithm == null || !algorithm.isString() || !"RS256".equals(algorithm.asString())) {
            throw new OidcProtocolException("the ID Token does not use RS256");
        }
        if (header.get("crit") != null) {
            throw new OidcProtocolException("the ID Token uses a critical header this client does not implement");
        }
    }

    private OidcProviderClient.SigningKey signingKey(JsonNode header) {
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
        return key;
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
}
