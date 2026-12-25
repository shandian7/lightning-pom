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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.audit.AuditChainEntry;
import com.lightningpom.core.audit.AuditEvent;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.credential.CredentialKeyring;
import com.lightningpom.core.mcp.McpClient;
import com.lightningpom.core.mcp.McpClientStore;
import com.lightningpom.core.page.PageRequest;
import com.lightningpom.core.page.PageResult;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.AuthorizationException;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import com.lightningpom.core.security.RoleEscalationException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class McpClientServiceTest {

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final Instant NOW = Instant.parse("2026-12-05T10:00:00Z");
    private static final CredentialKeyring KEYRING =
            new CredentialKeyring(Map.of(1, "0123456789abcdef0123456789abcdef".getBytes()), 1);

    @Test
    void registrationReturnsTheTokenOnceAndTheRowAuthenticatesIt() {
        FakeStore store = new FakeStore();
        McpClientService service = service(store);
        Principal owner = owner();

        McpClientService.Registration registration = service.register(owner, "Cursor", "cursor", Role.OPERATOR);

        assertTrue(registration.token().startsWith(McpToken.PREFIX));
        assertEquals("cursor", registration.client().clientId());
        assertEquals("OPERATOR", registration.client().role());
        assertEquals(1, store.rows.size());
        assertFalse(registration.client().toString().contains(registration.token()));

        McpToken.Identity identity = McpToken.verify(KEYRING, registration.token(), NOW);
        assertTrue(service.authenticate(identity, registration.token()).isPresent());
        assertFalse(service.authenticate(identity, registration.token() + "x").isPresent());
        assertTrue(service.test(owner, registration.client().id()).ok());
    }

    @Test
    void revocationIsImmediateAndTheTestSaysWhy() {
        FakeStore store = new FakeStore();
        McpClientService service = service(store);
        Principal owner = owner();
        McpClientService.Registration registration = service.register(owner, "Cursor", "cursor", Role.OBSERVER);
        McpToken.Identity identity = McpToken.verify(KEYRING, registration.token(), NOW);

        service.revoke(owner, registration.client().id());

        assertFalse(service.authenticate(identity, registration.token()).isPresent());
        McpClientService.TestResult result =
                service.test(owner, registration.client().id());
        assertFalse(result.ok());
        assertEquals("revoked", result.reason());
    }

    /**
     * The management action is deliberately not the same grant as OWNER: a custom role can carry it while
     * remaining far below OWNER. The MCP register door must not turn that into an OWNER token.
     */
    @Test
    void aCustomRoleCannotMintATokenAboveItsOwnGrant() {
        McpClientService service = service(new FakeStore());
        PermissionSnapshot limited = managerButNotOwner();
        Principal caller = new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OBSERVER));

        assertThrows(
                RoleEscalationException.class,
                () -> PermissionContext.callWith(
                        limited, () -> service.register(caller, "Cursor", "escalate", Role.OWNER)));
    }

    @Test
    void aCustomRoleCanStillMintATokenItActuallyHolds() {
        FakeStore store = new FakeStore();
        McpClientService service = service(store);
        PermissionSnapshot limited = managerButNotOwner();
        Principal caller = new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OBSERVER));

        McpClientService.Registration registration =
                PermissionContext.callWith(limited, () -> service.register(caller, "Cursor", "read", Role.OBSERVER));

        assertEquals("OBSERVER", registration.client().role());
        assertEquals(1, store.rows.size());
    }

    private static PermissionSnapshot managerButNotOwner() {
        Set<Action> actions = new LinkedHashSet<>(RoleBasedAuthorizer.grantsOf(Role.OBSERVER));
        actions.add(Action.MANAGE_MCP_CLIENTS);
        Map<ResourceType, ResolvedScope> scopes = new EnumMap<>(ResourceType.class);
        for (ResourceType type : ResourceType.values()) {
            scopes.put(type, ResolvedScope.all());
        }
        return new PermissionSnapshot(actions, Set.of(), Set.of(), scopes, false, List.of());
    }

    /**
     * The variable store and the MCP registry are separate grants: a role written to manage environment
     * variables answers 403 on every MCP management route instead of reaching the token door.
     */
    @Test
    void aVariablesManagerCannotOpenTheMcpDoor() {
        McpClientService service = service(new FakeStore());
        Set<Action> actions = new LinkedHashSet<>(RoleBasedAuthorizer.grantsOf(Role.OBSERVER));
        actions.add(Action.MANAGE_TENANT_VARIABLES);
        Map<ResourceType, ResolvedScope> scopes = new EnumMap<>(ResourceType.class);
        for (ResourceType type : ResourceType.values()) {
            scopes.put(type, ResolvedScope.all());
        }
        PermissionSnapshot variablesOnly =
                new PermissionSnapshot(actions, Set.of(), Set.of(), scopes, false, List.of());
        Principal caller = new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OBSERVER));

        assertThrows(
                AuthorizationException.class,
                () -> PermissionContext.callWith(
                        variablesOnly, () -> service.register(caller, "Cursor", "variables", Role.OBSERVER)));
        assertThrows(
                AuthorizationException.class,
                () -> PermissionContext.callWith(variablesOnly, () -> service.page(caller, PageRequest.of(1, 20))));
    }

    private static McpClientService service(FakeStore store) {
        return new McpClientService(
                store,
                KEYRING,
                new RecordingAudit(),
                Clock.fixed(NOW, Clock.systemUTC().getZone()));
    }

    private static Principal owner() {
        return new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OWNER));
    }

    private static final class FakeStore implements McpClientStore {
        private final Map<UUID, McpClient> rows = new LinkedHashMap<>();

        @Override
        public PageResult<McpClient> page(TenantId tenant, PageRequest request) {
            return PageResult.of(List.copyOf(rows.values()), rows.size(), request);
        }

        @Override
        public Optional<McpClient> find(TenantId tenant, UUID id) {
            return Optional.ofNullable(rows.get(id));
        }

        @Override
        public Optional<McpClient> findByClientId(TenantId tenant, String clientId) {
            return rows.values().stream()
                    .filter(row -> row.clientId().equals(clientId))
                    .findFirst();
        }

        @Override
        public void create(McpClient client) {
            rows.put(client.id(), client);
        }

        @Override
        public boolean revoke(TenantId tenant, UUID id, Instant revokedAt) {
            McpClient row = rows.get(id);
            if (row == null || !row.active()) {
                return false;
            }
            rows.put(
                    id,
                    new McpClient(
                            row.tenant(),
                            row.id(),
                            row.clientId(),
                            row.name(),
                            row.role(),
                            row.tokenPrefix(),
                            row.tokenSha256(),
                            row.tokenSecret(),
                            row.createdBy(),
                            row.createdAt(),
                            revokedAt,
                            row.lastUsedAt()));
            return true;
        }

        @Override
        public void touch(TenantId tenant, String clientId, Instant now) {
            findByClientId(tenant, clientId)
                    .ifPresent(row -> rows.put(
                            row.id(),
                            new McpClient(
                                    row.tenant(),
                                    row.id(),
                                    row.clientId(),
                                    row.name(),
                                    row.role(),
                                    row.tokenPrefix(),
                                    row.tokenSha256(),
                                    row.tokenSecret(),
                                    row.createdBy(),
                                    row.createdAt(),
                                    row.revokedAt(),
                                    now)));
        }
    }

    private static final class RecordingAudit implements AuditRecorder {
        private final List<AuditEvent> events = new ArrayList<>();

        @Override
        public void append(AuditEvent event) {
            events.add(event);
        }

        @Override
        public List<AuditChainEntry> chainAfter(TenantId tenant, long seq, int limit) {
            return List.of();
        }

        @Override
        public List<AuditChainEntry> chainBefore(TenantId tenant, long seq, int limit) {
            return List.of();
        }
    }
}
