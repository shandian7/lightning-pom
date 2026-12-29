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
package com.lightningpom.controlplane.mcp;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.security.Role;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * A self-attesting MCP client credential: tenant, client id, role, expiry and a nonce, signed with the
 * deployment's active credential key. The signature proves the token was minted by this deployment; the
 * request-time check in {@link McpTokenFilter} also matches the active {@code mcp_client} row and its stored
 * SHA-256, so revoking the row takes effect on the next request. Rotating the keyring or letting the token expire
 * revokes it as well. A client id is at most 32 characters so the derived audit actor fits.
 */
public final class McpToken {

    public static final String PREFIX = "lpmcp.";

    private McpToken() {}

    public record Identity(TenantId tenant, String clientId, Role role, Instant expiresAt, UUID nonce) {}

    public static String issue(
            CredentialKeyring keyring, TenantId tenant, String clientId, Role role, Instant expiresAt, UUID nonce) {
        requireClientId(clientId);
        String payload =
                tenant.value() + "|" + clientId + "|" + role.name() + "|" + expiresAt.toEpochMilli() + "|" + nonce;
        String encoded =
                Base64.getUrlEncoder().withoutPadding().encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        return PREFIX + encoded + "." + sign(keyring, encoded);
    }

    public static Identity verify(CredentialKeyring keyring, String token, Instant now) {
        String[] parts = requireSignedParts(token);
        if (!MessageDigest.isEqual(
                sign(keyring, parts[0]).getBytes(StandardCharsets.UTF_8), parts[1].getBytes(StandardCharsets.UTF_8))) {
            throw new IllegalArgumentException("an MCP token signature did not verify");
        }
        return parseIdentity(decodePayload(parts[0]), now);
    }

    private static String[] requireSignedParts(String token) {
        if (token == null || !token.startsWith(PREFIX)) {
            throw new IllegalArgumentException("not an MCP token");
        }
        String[] parts = token.substring(PREFIX.length()).split("\\.", -1);
        if (parts.length != 2) {
            throw new IllegalArgumentException("an MCP token has one payload and one signature");
        }
        return parts;
    }

    private static String decodePayload(String encoded) {
        try {
            return new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException malformed) {
            throw new IllegalArgumentException("an MCP token payload is not base64url", malformed);
        }
    }

    private static Identity parseIdentity(String payload, Instant now) {
        String[] fields = payload.split("\\|", -1);
        if (fields.length != 5) {
            throw new IllegalArgumentException("an MCP token payload is incomplete");
        }
        Role role;
        try {
            role = Role.valueOf(fields[2]);
        } catch (IllegalArgumentException unknown) {
            throw new IllegalArgumentException("an MCP token names an unknown role", unknown);
        }
        Identity identity = new Identity(
                new TenantId(UUID.fromString(fields[0])),
                fields[1],
                role,
                Instant.ofEpochMilli(Long.parseLong(fields[3])),
                UUID.fromString(fields[4]));
        requireClientId(identity.clientId());
        if (!identity.expiresAt().isAfter(now)) {
            throw new IllegalArgumentException("an MCP token has expired");
        }
        return identity;
    }

    private static String sign(CredentialKeyring keyring, String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(keyring.active(), "HmacSHA256"));
            return Base64.getUrlEncoder()
                    .withoutPadding()
                    .encodeToString(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("HmacSHA256 is not available", failure);
        }
    }

    private static void requireClientId(String clientId) {
        if (clientId == null || !clientId.matches("[a-z0-9][a-z0-9-]{0,31}")) {
            throw new IllegalArgumentException("an MCP client id is at most 32 lowercase letters, digits or dashes");
        }
    }
}
