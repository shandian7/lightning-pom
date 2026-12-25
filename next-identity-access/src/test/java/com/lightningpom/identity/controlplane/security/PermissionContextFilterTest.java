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
package com.lightningpom.identity.controlplane.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.security.Action;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionResolver;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.RoleBasedAuthorizer;
import jakarta.servlet.FilterChain;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class PermissionContextFilterTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final UUID USER = UUID.randomUUID();
    private static final Principal CALLER = new Principal(USER.toString(), TENANT, Set.of(Role.OWNER));

    private final PermissionResolver resolver = mock(PermissionResolver.class);
    private final TenantStore tenants = mock(TenantStore.class);
    private final PermissionContextFilter filter = new PermissionContextFilter(resolver, tenants);

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        PermissionContext.clear();
    }

    @Test
    void legacyPlatformAdministratorKeepsBothPlatformAndTenantGrants() throws Exception {
        signIn();
        when(tenants.statusOf(TENANT)).thenReturn(TenantStatus.ACTIVE);
        when(resolver.resolve(TENANT, USER.toString()))
                .thenReturn(new PermissionSnapshot(Set.of(), Set.of(), Set.of(), Map.of(), true, List.of()));
        when(resolver.isManaged(TENANT, USER.toString())).thenReturn(false);

        AtomicReference<PermissionSnapshot> seen = invoke();

        assertNotNull(seen.get());
        assertTrue(seen.get().platformAdmin());
        assertTrue(seen.get().actions().contains(Action.MANAGE_MEMBERSHIP));
    }

    /**
     * The upgrade window stays, but it is a binding rather than an absence: the caller's enum-role grants
     * are reconstructed explicitly, so the authorizer never sees "no context" and treats it as whole-tenant.
     */
    @Test
    void ordinaryLegacyMemberGetsAnExplicitLegacyBindingInsteadOfNoContext() throws Exception {
        signIn();
        when(tenants.statusOf(TENANT)).thenReturn(TenantStatus.ACTIVE);
        when(resolver.resolve(TENANT, USER.toString())).thenReturn(PermissionSnapshot.empty());
        when(resolver.isManaged(TENANT, USER.toString())).thenReturn(false);

        PermissionSnapshot seen = invoke().get();

        assertNotNull(seen);
        assertTrue(
                seen.actions().containsAll(RoleBasedAuthorizer.grantsOf(Role.OWNER)),
                "the legacy grant is rebuilt from the caller's roles");
        assertEquals(false, seen.platformAdmin());
    }

    @Test
    void managedMemberWithNoRolesRemainsBoundAndDenied() throws Exception {
        signIn();
        when(tenants.statusOf(TENANT)).thenReturn(TenantStatus.ACTIVE);
        when(resolver.resolve(TENANT, USER.toString())).thenReturn(PermissionSnapshot.empty());
        when(resolver.isManaged(TENANT, USER.toString())).thenReturn(true);

        PermissionSnapshot seen = invoke().get();

        assertNotNull(seen);
        assertTrue(seen.actions().isEmpty());
        assertEquals(false, seen.platformAdmin());
    }

    /**
     * Being a platform administrator is an account flag, not permission to keep operating a tenant whose
     * lifecycle an operator paused. The platform routes answer 403 like every other business route.
     */
    @Test
    void aSuspendedTenantRefusesPlatformAdministrationToo() throws Exception {
        signIn();
        when(tenants.statusOf(TENANT)).thenReturn(TenantStatus.SUSPENDED);
        when(resolver.resolve(TENANT, USER.toString()))
                .thenReturn(new PermissionSnapshot(Set.of(), Set.of(), Set.of(), Map.of(), true, List.of()));

        boolean[] reached = {false};
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(
                new MockHttpServletRequest("GET", "/api/v1/platform/tenants"),
                response,
                (request, answer) -> reached[0] = true);

        assertEquals(403, response.getStatus());
        assertFalse(reached[0], "a suspended tenant must not reach a platform route either");
    }

    @Test
    void aSuspendedTenantStillReachesTheNarrowRecoveryRoutes() throws Exception {
        signIn();
        when(tenants.statusOf(TENANT)).thenReturn(TenantStatus.SUSPENDED);
        when(resolver.resolve(TENANT, USER.toString()))
                .thenReturn(new PermissionSnapshot(Set.of(), Set.of(), Set.of(), Map.of(), true, List.of()));

        AtomicReference<PermissionSnapshot> seen = new AtomicReference<>();
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(
                new MockHttpServletRequest("GET", "/api/v1/session"),
                response,
                (request, answer) -> seen.set(PermissionContext.current()));

        assertEquals(200, response.getStatus());
        assertNull(seen.get(), "a recovery route runs without a bound permission snapshot");
    }

    private AtomicReference<PermissionSnapshot> invoke() throws Exception {
        AtomicReference<PermissionSnapshot> seen = new AtomicReference<>();
        FilterChain chain = (request, response) -> seen.set(PermissionContext.current());
        filter.doFilter(new MockHttpServletRequest("GET", "/api/v1/agents"), new MockHttpServletResponse(), chain);
        return seen;
    }

    private void signIn() {
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(CALLER, null, List.of()));
    }
}
