package com.lightningpom.controlplane.security;

import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionResolver;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RolePolicy;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Loads the caller's permission snapshot once per request and clears it afterwards.
 *
 * <p>A caller with no dynamic roles falls back to the legacy enum grants only while no
 * tenant_member_rbac marker exists; assignment/revocation writes that marker, so a deliberately cleared
 * member gets an empty snapshot and is denied. The fallback is the upgrade window for memberships the old
 * surface has not mirrored yet, never a permanent authorization path.
 */
public final class PermissionContextFilter extends OncePerRequestFilter {

    private final PermissionResolver resolver;
    private final TenantStore tenants;

    public PermissionContextFilter(PermissionResolver resolver, TenantStore tenants) {
        this.resolver = resolver;
        this.tenants = tenants;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        PermissionSnapshot snapshot = null;
        if (authentication != null && authentication.getPrincipal() instanceof Principal caller) {
            snapshot = resolver.resolve(caller.tenant(), caller.userId().toString());
            if (tenants.statusOf(caller.tenant()) == TenantStatus.SUSPENDED && !snapshot.platformAdmin()) {
                if (!isRecoveryRoute(request)) {
                    response.setStatus(403);
                    response.setContentType("application/json");
                    response.getWriter()
                            .write("{\"error\":\"this tenant is suspended\",\"code\":\"TENANT_SUSPENDED\"}");
                    return;
                }
                // The caller may probe the session, list their tenants, switch to an ACTIVE one, refresh CSRF
                // or sign out. No permission snapshot is bound for these narrowly scoped recovery routes.
                filterChain.doFilter(request, response);
                return;
            }
            if (snapshot.roles().isEmpty()
                    && !resolver.isManaged(caller.tenant(), caller.userId().toString())) {
                if (snapshot.platformAdmin()) {
                    // Platform administration is an account flag, not a tenant role. Keep it bound together
                    // with the caller's legacy tenant grants instead of replacing the whole snapshot with null.
                    snapshot = RolePolicy.legacySnapshot(caller, true);
                } else {
                    // No dynamic grant: the unbound ScopedValue is exactly the legacy fallback the use cases read.
                    snapshot = null;
                }
            }
        }
        if (snapshot == null) {
            filterChain.doFilter(request, response);
            return;
        }
        // The binding ends when the chain returns or throws; no finally block and nothing to restore.
        // ScopedValue.call declares bare Exception, so rethrow the two the servlet contract allows and let
        // anything else surface as an unchecked failure rather than changing this filter's throws clause.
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

    private static boolean isRecoveryRoute(HttpServletRequest request) {
        String method = request.getMethod();
        String path = request.getRequestURI();
        return ("GET".equals(method)
                        && ("/api/v1/session".equals(path)
                                || "/api/v1/csrf".equals(path)
                                || "/api/v1/tenants".equals(path)))
                || ("POST".equals(method) && ("/api/v1/tenants/select".equals(path) || "/api/v1/logout".equals(path)));
    }
}
