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

import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAPublicKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads the usable RS256 signing keys out of an issuer's JWKS document.
 *
 * <p>A malformed entry is skipped rather than failing the whole set: one bad key must not make a provider's
 * key rotation a denial of service for every valid key beside it. The document itself must still parse, and
 * at least one usable key must remain.
 */
final class OidcSigningKeys {

    private OidcSigningKeys() {}

    static List<OidcProviderClient.SigningKey> parse(byte[] body, JsonMapper json) {
        JsonNode document;
        try {
            document = json.readTree(body);
        } catch (JacksonException unreadable) {
            throw new OidcProtocolException("the JWKS document did not parse", unreadable);
        }
        JsonNode keys = document.get("keys");
        if (keys == null || !keys.isArray()) {
            throw new OidcProtocolException("the JWKS document has no keys array");
        }
        List<OidcProviderClient.SigningKey> out = new ArrayList<>();
        for (JsonNode key : keys) {
            signingKey(key).ifPresent(out::add);
        }
        if (out.isEmpty()) {
            throw new OidcProtocolException("the JWKS document holds no usable RS256 signing key");
        }
        return List.copyOf(out);
    }

    private static Optional<OidcProviderClient.SigningKey> signingKey(JsonNode key) {
        if (!"RSA".equals(fieldText(key, "kty"))) {
            return Optional.empty();
        }
        String use = fieldText(key, "use");
        String algorithm = fieldText(key, "alg");
        if ((use != null && !"sig".equals(use)) || (algorithm != null && !"RS256".equals(algorithm))) {
            return Optional.empty();
        }
        String modulus = fieldText(key, "n");
        String exponent = fieldText(key, "e");
        if (modulus == null || exponent == null) {
            return Optional.empty();
        }
        try {
            RSAPublicKey publicKey = (RSAPublicKey) KeyFactory.getInstance("RSA")
                    .generatePublic(new RSAPublicKeySpec(
                            new BigInteger(1, Base64.getUrlDecoder().decode(modulus)),
                            new BigInteger(1, Base64.getUrlDecoder().decode(exponent))));
            if (publicKey.getModulus().bitLength() < 2048) {
                return Optional.empty();
            }
            return Optional.of(new OidcProviderClient.SigningKey(fieldText(key, "kid"), publicKey));
        } catch (IllegalArgumentException | GeneralSecurityException bestEffortFailure) {
            // swallow: a malformed key is skipped rather than failing the whole set: one bad entry must not make a
            // provider's rotation a denial of service for every valid key beside it.
            System.getLogger(OidcProviderClient.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
            return Optional.empty();
        }
    }

    private static String fieldText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null ? null : value.asString();
    }
}
