package com.lightningpom.controlplane.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

    @Test
    void ordinaryLegacyMemberKeepsTheUnboundFallback() throws Exception {
        signIn();
        when(tenants.statusOf(TENANT)).thenReturn(TenantStatus.ACTIVE);
        when(resolver.resolve(TENANT, USER.toString())).thenReturn(PermissionSnapshot.empty());
        when(resolver.isManaged(TENANT, USER.toString())).thenReturn(false);

        assertNull(invoke().get());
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
