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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.ai.controlplane.kb.RecordingAudit;
import com.lightningpom.controlplane.mcp.McpClientService;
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
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionResolver;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.ResolvedScope;
import com.lightningpom.core.security.ResourceType;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RoleBasedAuthorizer;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * The MCP door is not allowed to fall back to the static tenant-wide role table. Every request has to carry
 * the creator's current snapshot, narrowed by the role on the token.
 */
class McpTokenFilterTest {

    private static final TenantId TENANT = new TenantId(UUID.randomUUID());
    private static final Instant NOW = Instant.parse("2026-12-05T10:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, Clock.systemUTC().getZone());
    private static final CredentialKeyring KEYRING =
            new CredentialKeyring(Map.of(1, "0123456789abcdef0123456789abcdef".getBytes()), 1);

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void theTokenRoleNarrowsTheCreatorsCurrentSnapshot() throws Exception {
        Principal creator = owner();
        PermissionSnapshot current = snapshot(Role.OBSERVER, true);
        TestRig rig = new TestRig(creator, current, true);
        PermissionSnapshot[] seen = new PermissionSnapshot[1];
        Authentication[] authentication = new Authentication[1];
        MockHttpServletRequest request = rig.request();

        rig.filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {
            seen[0] = PermissionContext.current();
            authentication[0] = SecurityContextHolder.getContext().getAuthentication();
        });

        assertFalse(seen[0].allows(Action.MANAGE_TENANT_VARIABLES), "the OBSERVER token cannot manage variables");
        assertTrue(seen[0].allows(Action.READ_AGENTS));
        assertEquals(RoleBasedAuthorizer.grantsOf(Role.OBSERVER), seen[0].actions());
        assertEquals(ResolvedScope.all(), seen[0].scopeOf(ResourceType.AGENT));
        assertEquals(
                "ROLE_OBSERVER",
                authentication[0].getAuthorities().iterator().next().getAuthority());
        assertEquals("door", request.getAttribute(McpTokenFilter.CLIENT_ATTRIBUTE));
        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Test
    void aRoleTakenFromTheCreatorIsNotRestoredByTheToken() throws Exception {
        Principal creator = owner();
        TestRig rig = new TestRig(creator, PermissionSnapshot.empty(), true);
        PermissionSnapshot[] seen = new PermissionSnapshot[1];

        rig.filter.doFilter(
                rig.request(), new MockHttpServletResponse(), (req, res) -> seen[0] = PermissionContext.current());

        assertTrue(seen[0].actions().isEmpty(), "an empty managed snapshot must stay empty, not fall back to OWNER");
        assertFalse(seen[0].allows(Action.READ_AGENTS));
    }

    @Test
    void anUnmanagedMembershipKeepsTheLegacyUpgradeWindow() throws Exception {
        Principal creator = owner();
        TestRig rig = new TestRig(creator, PermissionSnapshot.empty(), false);
        PermissionSnapshot[] seen = new PermissionSnapshot[1];

        rig.filter.doFilter(
                rig.request(), new MockHttpServletResponse(), (req, res) -> seen[0] = PermissionContext.current());

        assertTrue(seen[0].allows(Action.READ_AGENTS), "the token role is the only legacy grant this door can rebuild");
        assertFalse(seen[0].allows(Action.MANAGE_TENANT_VARIABLES));
    }

    /**
     * The failure mode the contract forbids: a request whose snapshot could not be built must end in an
     * empty grant or a refusal, never in the whole-tenant scope the old null fallback handed out.
     */
    @Test
    void aMissingSnapshotNeverBecomesAWholeTenantScope() throws Exception {
        Principal creator = owner();
        TestRig rig = new TestRig(creator, PermissionSnapshot.empty(), true);
        ResolvedScope[] seen = new ResolvedScope[1];
        boolean[] denied = new boolean[1];

        rig.filter.doFilter(rig.request(), new MockHttpServletResponse(), (req, res) -> {
            try {
                seen[0] = RoleBasedAuthorizer.requireRows(
                        new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OBSERVER)),
                        Action.READ_AGENTS,
                        ResourceType.AGENT);
            } catch (RuntimeException refused) {
                denied[0] = true;
            }
        });

        assertTrue(
                denied[0] || !seen[0].allows(UUID.randomUUID(), "somebody-else", "operator"),
                "a missing snapshot opened rows it was never granted");
    }

    private static Principal owner() {
        return new Principal(UUID.randomUUID().toString(), TENANT, Set.of(Role.OWNER));
    }

    private static PermissionSnapshot snapshot(Role role, boolean managed) {
        Set<Action> actions = new LinkedHashSet<>(RoleBasedAuthorizer.grantsOf(role));
        if (managed) {
            actions.add(Action.MANAGE_TENANT_VARIABLES);
        }
        Map<ResourceType, ResolvedScope> scopes = new EnumMap<>(ResourceType.class);
        for (ResourceType type : ResourceType.values()) {
            scopes.put(type, ResolvedScope.all());
        }
        return new PermissionSnapshot(actions, Set.of(), Set.of(), scopes, false, List.of());
    }

    /** A registered client plus a resolver that reports exactly one creator snapshot. */
    private static final class TestRig {
        private final McpClientService service;
        private final McpClientService.View client;
        private final McpTokenFilter filter;
        private final String token;

        TestRig(Principal creator, PermissionSnapshot snapshot, boolean managed) {
            FakeStore store = new FakeStore();
            service = new McpClientService(store, KEYRING, new RecordingAudit(), CLOCK);
            McpClientService.Registration registration = service.register(creator, "Door", "door", Role.OBSERVER);
            client = registration.client();
            token = registration.token();
            filter = new McpTokenFilter(
                    service,
                    KEYRING,
                    CLOCK,
                    new FakePermissions(Map.of(creator.id(), snapshot), managed ? Set.of(creator.id()) : Set.of()));
        }

        MockHttpServletRequest request() {
            MockHttpServletRequest request = new MockHttpServletRequest("POST", McpTokenFilter.PATH);
            request.addHeader("Authorization", "Bearer " + token);
            return request;
        }
    }

    private static final class FakePermissions implements PermissionResolver {
        private final Map<String, PermissionSnapshot> snapshots;
        private final Set<String> managed;

        FakePermissions(Map<String, PermissionSnapshot> snapshots, Set<String> managed) {
            this.snapshots = snapshots;
            this.managed = managed;
        }

        @Override
        public PermissionSnapshot resolve(TenantId tenant, String userId) {
            return snapshots.getOrDefault(userId, PermissionSnapshot.empty());
        }

        @Override
        public boolean isManaged(TenantId tenant, String userId) {
            return managed.contains(userId);
        }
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
                    .filter(row -> row.tenant().equals(tenant) && row.clientId().equals(clientId))
                    .findFirst();
        }

        @Override
        public void create(McpClient client) {
            rows.put(client.id(), client);
        }

        @Override
        public boolean revoke(TenantId tenant, UUID id, Instant revokedAt) {
            return rows.remove(id) != null;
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
