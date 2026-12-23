package com.lightningpom.platform.controlplane.security;

import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionResolver;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RolePolicy;
import com.lightningpom.platform.controlplane.config.ErrorContractHandlers;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Loads the caller's permission snapshot once per request and binds it for the row-scoped authorizer.
 *
 * <p>It mirrors the identity service's own context filter: a member with no dynamic roles falls back to
 * the legacy enum grants during the migration window, and a suspended tenant is refused before any
 * handler runs. The snapshot is bound only for the duration of the chain call.
 */
public final class PermissionBindingFilter extends OncePerRequestFilter {

    private final PermissionResolver resolver;
    private final TenantStore tenants;

    public PermissionBindingFilter(PermissionResolver resolver, TenantStore tenants) {
        this.resolver = resolver;
        this.tenants = tenants;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof Principal caller)) {
            filterChain.doFilter(request, response);
            return;
        }
        if (tenants.statusOf(caller.tenant()) == TenantStatus.SUSPENDED) {
            ErrorContractHandlers.writeTenantSuspended(response);
            return;
        }
        PermissionSnapshot snapshot =
                resolver.resolve(caller.tenant(), caller.userId().toString());
        if (snapshot == null) {
            snapshot = RolePolicy.legacySnapshot(caller, false);
        } else if (snapshot.roles().isEmpty()
                && !resolver.isManaged(caller.tenant(), caller.userId().toString())) {
            snapshot = RolePolicy.legacySnapshot(caller, snapshot.platformAdmin());
        }
        try {
            PermissionContext.callChecked(snapshot, () -> {
                filterChain.doFilter(request, response);
                return null;
            });
        } catch (ServletException | IOException documented) {
            throw documented;
        } catch (Exception unexpected) {
            throw new IllegalStateException("the filter chain failed unexpectedly", unexpected);
        }
    }
}
