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
package com.lightningpom.ai.controlplane.mcp;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.credential.CredentialKeyring;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * The two-step gate for a write or destructive tool: the first call returns a short-lived preview token bound
 * to the tool, the exact arguments and the client; the second call must present it with {@code confirm=true}.
 * The token is signed with the active keyring key, so it cannot be replayed after a rotation or expiry.
 */
public final class McpConfirmation {

    public static final String PREFIX = "lpc.";

    private McpConfirmation() {}

    /**
     * An issued token and the random id inside it.
     *
     * <p>The id travels with the token so the caller can hand it to the single-use store
     * ({@code McpConfirmationStore}) without parsing the signed payload itself: the signature is the only
     * thing that makes the id trustworthy, and the caller verifies first.
     */
    public record Issued(String token, String tokenId) {}

    public static Issued issue(
            CredentialKeyring keyring,
            TenantId tenant,
            String clientId,
            String tool,
            Map<String, Object> args,
            Instant expiresAt) {
        String tokenId = UUID.randomUUID().toString();
        String payload = tenant.value() + "|" + clientId + "|" + tool + "|" + digest(args) + "|"
                + expiresAt.toEpochMilli() + "|" + tokenId;
        String encoded = encode(payload.getBytes(StandardCharsets.UTF_8));
        return new Issued(PREFIX + encoded + "." + sign(keyring, encoded), tokenId);
    }

    /**
     * Verifies the token's signature, binding and expiry, and hands back the token id it carries.
     *
     * <p>The caller spends that id through {@code McpConfirmationStore.consume} before executing anything:
     * a token whose signature is valid twice is still only good once.
     */
    public static String verify(
            CredentialKeyring keyring,
            String token,
            TenantId tenant,
            String clientId,
            String tool,
            Map<String, Object> args,
            Instant now) {
        String[] parts = requireSignedParts(token);
        if (!MessageDigest.isEqual(
                sign(keyring, parts[0]).getBytes(StandardCharsets.UTF_8), parts[1].getBytes(StandardCharsets.UTF_8))) {
            throw new IllegalArgumentException("a confirmation token signature did not verify");
        }
        return parseConfirmedCall(decodePayload(parts[0]), tenant, clientId, tool, args, now);
    }

    private static String[] requireSignedParts(String token) {
        if (token == null || !token.startsWith(PREFIX)) {
            throw new IllegalArgumentException("a confirmation token is required");
        }
        String[] parts = token.substring(PREFIX.length()).split("\\.", -1);
        if (parts.length != 2) {
            throw new IllegalArgumentException("a confirmation token is malformed");
        }
        return parts;
    }

    private static String decodePayload(String encoded) {
        try {
            return new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException malformed) {
            throw new IllegalArgumentException("a confirmation token payload is not base64url", malformed);
        }
    }

    private static String parseConfirmedCall(
            String payload, TenantId tenant, String clientId, String tool, Map<String, Object> args, Instant now) {
        String[] fields = payload.split("\\|", -1);
        if (fields.length != 6) {
            throw new IllegalArgumentException("a confirmation token payload is incomplete");
        }
        if (!fields[0].equals(tenant.value().toString())
                || !fields[1].equals(clientId)
                || !fields[2].equals(tool)
                || !fields[3].equals(digest(args))) {
            throw new IllegalArgumentException("a confirmation token does not match this call");
        }
        if (Instant.ofEpochMilli(Long.parseLong(fields[4])).isBefore(now)) {
            throw new IllegalArgumentException("a confirmation token has expired");
        }
        return fields[5];
    }

    private static String digest(Map<String, Object> args) {
        try {
            Map<String, Object> canonical = new TreeMap<>(args == null ? Map.of() : args);
            canonical.remove("confirm");
            canonical.remove("confirmationToken");
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(McpJson.write(canonical).getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is not available", failure);
        }
    }

    private static String encode(byte[] value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }

    private static String sign(CredentialKeyring keyring, String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(keyring.active(), "HmacSHA256"));
            return encode(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("HmacSHA256 is not available", failure);
        }
    }
}
