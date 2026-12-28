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

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Short-lived HMAC-signed tokens for the {@code /internal/**} door.
 *
 * <p>The deployment's pre-existing header value was a static shared secret: a header captured from a log or
 * a misbehaving peer stayed usable for as long as nobody rotated it, and it said nothing about which peer
 * sent it or which route it was meant for. A signed token keeps the HMAC deployment key but binds every
 * header to five claims: the calling service ({@code iss}), the owning service ({@code aud}), the exact
 * request ({@code METHOD /path}), and a bounded lifetime ({@code iat}/{@code exp}, two minutes by default).
 *
 * <p>The encoding is deliberately small and dependency-free: {@code v1.<base64url(payload)>.<base64url(hmac)>}
 * where the HMAC-SHA256 covers {@code v1.<base64url(payload)>}. Nothing here logs a key, a token or a claim
 * value; a rejection carries a stable enum reason for metrics and diagnostics.
 */
public final class InternalServiceTokens {

    /** Token version prefix; a second format can be added without guessing at old payloads. */
    public static final String PREFIX = "v1.";

    /** How long a freshly minted token stays valid. */
    public static final Duration DEFAULT_TTL = Duration.ofMinutes(2);

    /** Upper bound accepted by the verifier; a token minted with a longer lifetime is malformed. */
    public static final Duration MAX_TTL = Duration.ofMinutes(5);

    private static final long CLOCK_SKEW_SECONDS = 30;
    private static final int MAX_SCOPE_LENGTH = 2_048;
    private static final int MAX_NAME_LENGTH = 128;
    private static final Pattern SERVICE_NAME = Pattern.compile("[a-z0-9][a-z0-9-]{0,63}");

    /** The five signed claims of one internal request. */
    public record Claims(String issuer, String audience, String scope, Instant issuedAt, Instant expiresAt) {}

    /** Why a presented token was refused; stable reasons for metrics and structured logs. */
    public enum Rejection {
        MALFORMED,
        SIGNATURE,
        ISSUER,
        AUDIENCE,
        SCOPE,
        EXPIRED,
        NOT_YET_VALID,
        TTL_TOO_LONG
    }

    /** The verifier's answer; {@code rejection == null} means the token was accepted. */
    public record Verification(String issuer, Rejection rejection) {
        public boolean accepted() {
            return rejection == null;
        }
    }

    private InternalServiceTokens() {}

    /** Mints a signed token for {@code claims} with {@code key}). */
    public static String issue(String key, Claims claims) {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("an internal signing key is required");
        }
        requireText(claims.issuer(), "issuer");
        requireText(claims.audience(), "audience");
        requireText(claims.scope(), "scope");
        String payload = String.join(
                "\n",
                claims.issuer(),
                claims.audience(),
                claims.scope(),
                Long.toString(claims.issuedAt().getEpochSecond()),
                Long.toString(claims.expiresAt().getEpochSecond()));
        String signed = PREFIX
                + Base64.getUrlEncoder().withoutPadding().encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        return signed + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(hmac(key, signed));
    }

    /**
     * Verifies a presented signed token against one or more deployment keys (current and previous during
     * rotation) and against the owning service and request the caller claims.
     */
    public static Verification verify(
            String token, List<String> keys, String expectedAudience, String expectedScope, Instant now) {
        Parsed parsed = parse(token);
        if (parsed == null) {
            return new Verification(null, Rejection.MALFORMED);
        }
        if (!signatureMatches(parsed, keys)) {
            return new Verification(parsed.issuer, Rejection.SIGNATURE);
        }
        return new Verification(parsed.issuer, claimRejection(parsed, expectedAudience, expectedScope, now));
    }

    /** True when the header looks like a signed token rather than a legacy static secret. */
    public static boolean looksSigned(String token) {
        if (token == null || !token.startsWith(PREFIX)) {
            return false;
        }
        String[] parts = token.split("\\.", 3);
        return parts.length == 3 && !parts[1].isEmpty() && !parts[2].isEmpty();
    }

    /** The issuer field before signature verification; null for a malformed token. */
    public static String unverifiedIssuer(String token) {
        Parsed parsed = parse(token);
        return parsed == null ? null : parsed.issuer;
    }

    /**
     * Canonical short service name: lower-case, without the {@code lightningpom-} prefix Spring's
     * {@code spring.application.name} carries. Both sides of the door run through this one rule so a token's
     * {@code iss}/{@code aud} cannot drift from the audience map.
     */
    public static String normalizeServiceName(String applicationName) {
        if (applicationName == null) {
            return "";
        }
        String normalized = applicationName.trim().toLowerCase(Locale.ROOT);
        return normalized.startsWith("lightningpom-") ? normalized.substring("lightningpom-".length()) : normalized;
    }

    private record Parsed(
            String issuer,
            String audience,
            String scope,
            Instant issuedAt,
            Instant expiresAt,
            String signed,
            byte[] signature) {}

    private static Rejection claimRejection(Parsed parsed, String expectedAudience, String expectedScope, Instant now) {
        if (!SERVICE_NAME.matcher(parsed.issuer).matches()) {
            return Rejection.ISSUER;
        }
        if (!Objects.equals(expectedAudience, parsed.audience)) {
            return Rejection.AUDIENCE;
        }
        if (!Objects.equals(expectedScope, parsed.scope)) {
            return Rejection.SCOPE;
        }
        if (now.isBefore(parsed.issuedAt.minusSeconds(CLOCK_SKEW_SECONDS))) {
            return Rejection.NOT_YET_VALID;
        }
        if (!now.isBefore(parsed.expiresAt)) {
            return Rejection.EXPIRED;
        }
        if (!parsed.expiresAt.isAfter(parsed.issuedAt)
                || Duration.between(parsed.issuedAt, parsed.expiresAt)
                                .compareTo(MAX_TTL.plusSeconds(CLOCK_SKEW_SECONDS))
                        > 0) {
            return Rejection.TTL_TOO_LONG;
        }
        return null;
    }

    private static Parsed parse(String token) {
        if (!looksSigned(token)) {
            return null;
        }
        String[] parts = token.split("\\.", 3);
        String payload;
        byte[] signature;
        try {
            payload = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
            signature = Base64.getUrlDecoder().decode(parts[2]);
        } catch (IllegalArgumentException malformed) {
            return null;
        }
        String[] fields = payload.split("\n", -1);
        if (fields.length != 5 || fields[0].isBlank() || fields[1].isBlank() || fields[2].isBlank()) {
            return null;
        }
        if (fields[0].length() > MAX_NAME_LENGTH
                || fields[1].length() > MAX_NAME_LENGTH
                || fields[2].length() > MAX_SCOPE_LENGTH) {
            return null;
        }
        try {
            Instant issuedAt = Instant.ofEpochSecond(Long.parseLong(fields[3]));
            Instant expiresAt = Instant.ofEpochSecond(Long.parseLong(fields[4]));
            return new Parsed(fields[0], fields[1], fields[2], issuedAt, expiresAt, PREFIX + parts[1], signature);
        } catch (NumberFormatException | DateTimeException malformed) {
            return null;
        }
    }

    private static boolean signatureMatches(Parsed parsed, List<String> keys) {
        if (keys == null) {
            return false;
        }
        for (String key : keys) {
            if (key == null || key.isBlank()) {
                continue;
            }
            if (MessageDigest.isEqual(hmac(key, parsed.signed), parsed.signature)) {
                return true;
            }
        }
        return false;
    }

    private static byte[] hmac(String key, String input) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal(input.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException | InvalidKeyException impossible) {
            throw new IllegalStateException("HmacSHA256 is required by the platform", impossible);
        }
    }

    private static void requireText(String value, String what) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(what + " is required");
        }
    }
}
