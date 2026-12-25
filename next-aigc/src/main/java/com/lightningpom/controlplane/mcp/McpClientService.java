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

import com.lightningpom.controlplane.crypto.AesGcmBox;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditDetails;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.audit.AuditTargets;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.mcp.McpClient;
import com.lightningpom.core.mcp.McpClientStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.security.RolePolicy;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Registration, revocation and request-time authentication for MCP clients. The plaintext token is returned once
 * by {@link #register}; every read route returns {@link View}, which has no token, hash or ciphertext field.
 */
public final class McpClientService {

    public static final String CREATE_ACTION = "mcp.client.create";
    public static final String REVOKE_ACTION = "mcp.client.revoke";

    private static final Duration TOKEN_LIFETIME = Duration.ofDays(90);

    private final McpClientStore store;
    private final CredentialKeyring keyring;
    private final AesGcmBox box;
    private final AuditRecorder audit;
    private final Clock clock;

    public McpClientService(McpClientStore store, CredentialKeyring keyring, AuditRecorder audit, Clock clock) {
        this.store = store;
        this.keyring = keyring;
        this.box = new AesGcmBox(keyring, "MCP client token");
        this.audit = audit;
        this.clock = clock;
    }

    public PageResult<View> page(Principal caller, PageRequest request) {
        requireOwner(caller);
        PageResult<McpClient> rows = store.page(caller.tenant(), request);
        return PageResult.of(rows.records().stream().map(View::of).toList(), rows.total(), request);
    }

    public Registration register(Principal caller, String name, String clientId, Role role) {
        requireOwner(caller);
        if (name == null || name.isBlank() || name.length() > 128) {
            throw new IllegalArgumentException("a client name is required and at most 128 characters");
        }
        if (role == null) {
            throw new IllegalArgumentException("a client role is required");
        }
        // The management action is not the same grant as the role being minted: a custom role can carry
        // MANAGE_MCP_CLIENTS without holding everything OWNER does. Without this check such a member could
        // mint an OWNER token and use the MCP door to reach actions the console refuses them.
        RolePolicy.requireLegacyRolesSubset(caller, Set.of(role));
        Instant now = clock.instant();
        Instant expiresAt = now.plus(TOKEN_LIFETIME);
        String token = McpToken.issue(keyring, caller.tenant(), clientId, role, expiresAt, UUID.randomUUID());
        McpClient client = new McpClient(
                caller.tenant(),
                UUID.randomUUID(),
                clientId,
                name,
                role,
                token.substring(0, Math.min(12, token.length())),
                sha256(token),
                box.seal(token.getBytes(StandardCharsets.UTF_8), aad(caller.tenant(), clientId)),
                caller.id(),
                now,
                null,
                null);
        store.create(client);
        audit.append(AuditEvent.of(
                caller.tenant(),
                caller.id(),
                CREATE_ACTION,
                AuditTargets.TENANT,
                AuditDetails.of("name", name, "clientId", clientId, "role", role.name()),
                now));
        return new Registration(View.of(client), token);
    }

    public View revoke(Principal caller, UUID id) {
        requireOwner(caller);
        Instant now = clock.instant();
        if (!store.revoke(caller.tenant(), id, now)) {
            throw new IllegalArgumentException("no active MCP client " + id + " in this tenant");
        }
        McpClient client = store.find(caller.tenant(), id).orElseThrow();
        audit.append(AuditEvent.of(
                caller.tenant(),
                caller.id(),
                REVOKE_ACTION,
                AuditTargets.TENANT,
                AuditDetails.of("clientId", client.clientId(), "name", client.name()),
                now));
        return View.of(client);
    }

    /** Proves the stored token still opens and still names this row, without sending it anywhere. */
    public TestResult test(Principal caller, UUID id) {
        requireOwner(caller);
        McpClient client = store.find(caller.tenant(), id)
                .orElseThrow(() -> new IllegalArgumentException("no MCP client " + id + " in this tenant"));
        if (!client.active()) {
            return new TestResult(false, client.clientId(), client.role().name(), "revoked");
        }
        String token = new String(
                box.openBytes(client.tokenSecret(), aad(client.tenant(), client.clientId())), StandardCharsets.UTF_8);
        McpToken.Identity identity = McpToken.verify(keyring, token, clock.instant());
        boolean ok = identity.tenant().equals(client.tenant())
                && identity.clientId().equals(client.clientId())
                && identity.role() == client.role()
                && MessageDigest.isEqual(
                        sha256(token).getBytes(StandardCharsets.UTF_8),
                        client.tokenSha256().getBytes(StandardCharsets.UTF_8));
        return new TestResult(ok, client.clientId(), client.role().name(), ok ? "ok" : "token mismatch");
    }

    /**
     * The request-time check behind {@link McpTokenFilter}: a token that verifies cryptographically but has no
     * active row, or whose hash no longer matches, is refused. A successful check records activity.
     */
    public Optional<McpClient> authenticate(McpToken.Identity identity, String token) {
        Optional<McpClient> found = store.findByClientId(identity.tenant(), identity.clientId())
                .filter(McpClient::active)
                .filter(client -> client.role() == identity.role())
                .filter(client -> MessageDigest.isEqual(
                        sha256(token).getBytes(StandardCharsets.UTF_8),
                        client.tokenSha256().getBytes(StandardCharsets.UTF_8)));
        found.ifPresent(client -> store.touch(client.tenant(), client.clientId(), clock.instant()));
        return found;
    }

    private static void requireOwner(Principal caller) {
        RoleBasedAuthorizer.require(caller, Action.MANAGE_MCP_CLIENTS, caller.tenant());
    }

    private static byte[] aad(TenantId tenant, String clientId) {
        return ("mcp-client:" + tenant + "|" + clientId).getBytes(StandardCharsets.UTF_8);
    }

    private static String sha256(String value) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                out.append("%02x".formatted(b));
            }
            return out.toString();
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is not available", failure);
        }
    }

    public record View(
            UUID id,
            String clientId,
            String name,
            String role,
            String tokenPrefix,
            String createdBy,
            Instant createdAt,
            Instant revokedAt,
            Instant lastUsedAt) {
        static View of(McpClient client) {
            return new View(
                    client.id(),
                    client.clientId(),
                    client.name(),
                    client.role().name(),
                    client.tokenPrefix(),
                    client.createdBy(),
                    client.createdAt(),
                    client.revokedAt(),
                    client.lastUsedAt());
        }
    }

    public record Registration(View client, String token) {}

    public record TestResult(boolean ok, String clientId, String role, String reason) {}
}
