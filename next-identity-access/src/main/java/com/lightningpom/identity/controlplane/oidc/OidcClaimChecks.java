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
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import tools.jackson.databind.JsonNode;

/** Issuer, audience, nonce and lifetime claim checks for {@link OidcTokenVerifier}. */
final class OidcClaimChecks {

    private static final Duration CLOCK_LEEWAY = Duration.ofSeconds(60);

    private final String issuer;
    private final String clientId;

    OidcClaimChecks(String issuer, String clientId) {
        this.issuer = issuer;
        this.clientId = clientId;
    }

    void requireIssuer(JsonNode payload) {
        JsonNode value = payload.get("iss");
        if (value == null || !value.isString() || !issuer.equals(value.asString())) {
            throw new OidcProtocolException("the ID Token's issuer is not the configured issuer");
        }
    }

    void requireAudience(JsonNode payload) {
        JsonNode audience = payload.get("aud");
        if (audience == null) {
            throw new OidcProtocolException("the ID Token has no audience");
        }
        int count = audienceCount(audience);
        if (!namesThisClient(audience)) {
            throw new OidcProtocolException("the ID Token's audience does not name this client");
        }
        requireAuthorizedParty(payload.get("azp"), count);
    }

    private static int audienceCount(JsonNode audience) {
        if (audience.isString()) {
            return 1;
        }
        if (audience.isArray()) {
            return audience.size();
        }
        throw new OidcProtocolException("the ID Token's audience is neither a string nor an array");
    }

    private boolean namesThisClient(JsonNode audience) {
        if (audience.isString()) {
            return clientId.equals(audience.asString());
        }
        return containsClient(audience);
    }

    private boolean containsClient(JsonNode audience) {
        for (JsonNode value : audience) {
            if (value.isString() && clientId.equals(value.asString())) {
                return true;
            }
        }
        return false;
    }

    private void requireAuthorizedParty(JsonNode authorizedParty, int audienceCount) {
        if (authorizedParty != null) {
            if (!authorizedParty.isString() || !clientId.equals(authorizedParty.asString())) {
                throw new OidcProtocolException("the ID Token's azp is not this client");
            }
        } else if (audienceCount > 1) {
            throw new OidcProtocolException("the ID Token has several audiences and no azp");
        }
    }

    void requireNonce(JsonNode payload, String expected) {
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

    void checkLifetime(JsonNode payload, Instant now) {
        long nowSeconds = now.getEpochSecond();
        long leeway = CLOCK_LEEWAY.toSeconds();
        if (requiredNumber(payload, "exp") < nowSeconds - leeway) {
            throw new OidcProtocolException("the ID Token has expired");
        }
        if (requiredNumber(payload, "iat") > nowSeconds + leeway) {
            throw new OidcProtocolException("the ID Token was issued in the future");
        }
        requireNotBefore(payload.get("nbf"), nowSeconds + leeway);
    }

    private static void requireNotBefore(JsonNode notBefore, long latestAllowed) {
        if (notBefore == null) {
            return;
        }
        if (!notBefore.isNumber()) {
            throw new OidcProtocolException("the ID Token's nbf is not a number");
        }
        if (notBefore.longValue() > latestAllowed) {
            throw new OidcProtocolException("the ID Token is not valid yet");
        }
    }

    static String subjectOf(JsonNode payload) {
        String subject = requiredString(payload, "sub");
        if (subject.length() > OidcIdentity.MAX_IDENTIFIER_CHARS) {
            throw new OidcProtocolException("the ID Token's subject is too long");
        }
        return subject;
    }

    static String requiredString(JsonNode payload, String field) {
        JsonNode value = payload.get(field);
        if (value == null || !value.isString() || value.asString().isBlank()) {
            throw new OidcProtocolException("the ID Token has no " + field);
        }
        return value.asString();
    }

    static String optionalString(JsonNode payload, String field) {
        JsonNode value = payload.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isString()) {
            throw new OidcProtocolException("the ID Token's " + field + " is not a string");
        }
        return value.asString().isBlank() ? null : value.asString();
    }

    static boolean verifiedEmail(JsonNode payload) {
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
