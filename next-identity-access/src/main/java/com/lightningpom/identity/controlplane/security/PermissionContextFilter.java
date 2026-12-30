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
 * Loads the caller's permission snapshot once per request and clears it afterwards.
 *
 * <p>A caller with no dynamic roles falls back to the legacy enum grants only while no
 * tenant_member_rbac marker exists; assignment/revocation writes that marker, so a deliberately cleared
 * member gets an empty snapshot and is denied. The fallback is the upgrade window for memberships the old
 * surface has not mirrored yet, never a permanent authorization path.
 *
 * <p>Suspended tenants are refused here (403 TENANT_SUSPENDED) except on the narrow recovery routes, and
 * suspension also ends what is already open: {@code SetTenantStatusUseCase} closes the tenant's terminal
 * websockets, its agent command sockets and every operator session row in the same move. The refusal covers
 * the platform-administration routes too: being a platform administrator is an account flag, not permission
 * to keep operating a tenant whose lifecycle an operator has paused. Execution points that sit outside this
 * filter are checked against the status too - the build/release runners and the pipeline cron scheduler refuse
 * to start new work for a suspended tenant, so a suspend cannot be bypassed by a request that only those paths
 * serve. The remaining long-lived surfaces (AI SSE streams included) end at their own client disconnect or
 * idle timeout, and each of their requests passes this filter first.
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
        if (!(authentication != null && authentication.getPrincipal() instanceof Principal caller)) {
            filterChain.doFilter(request, response);
            return;
        }
        PermissionSnapshot snapshot =
                resolver.resolve(caller.tenant(), caller.userId().toString());
        if (tenants.statusOf(caller.tenant()) == TenantStatus.SUSPENDED) {
            proceedAsSuspendedTenant(request, response, filterChain);
            return;
        }
        snapshot = applyLegacyFallback(caller, snapshot);
        if (snapshot == null) {
            filterChain.doFilter(request, response);
            return;
        }
        bindSnapshotAndContinue(snapshot, request, response, filterChain);
    }

    /**
     * A suspended tenant is refused except on the recovery routes; those continue down the chain with no
     * snapshot bound. Anything else answers 403 and stops.
     */
    private void proceedAsSuspendedTenant(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws IOException, ServletException {
        if (!isRecoveryRoute(request)) {
            ErrorContractHandlers.writeTenantSuspended(response);
            return;
        }
        // The caller may probe the session, list their tenants, switch to an ACTIVE one, refresh CSRF
        // or sign out. No permission snapshot is bound for these narrowly scoped recovery routes.
        filterChain.doFilter(request, response);
    }

    /**
     * Keeps an empty dynamic snapshot meaningful during the upgrade window: a platform administrator keeps
     * their legacy grants, anybody else gets the migration-window legacy shape.
     */
    private PermissionSnapshot applyLegacyFallback(Principal caller, PermissionSnapshot snapshot) {
        if (snapshot.roles().isEmpty()
                && !resolver.isManaged(caller.tenant(), caller.userId().toString())) {
            if (snapshot.platformAdmin()) {
                // Platform administration is an account flag, not a tenant role. Keep it bound together
                // with the caller's legacy tenant grants instead of replacing the whole snapshot with null.
                return RolePolicy.legacySnapshot(caller, true);
            }
            // No dynamic grant: the migration-window shape. It is still an explicit binding - a
            // deliberate legacy grant computed from the caller - never an absent context that the
            // authorizer would silently treat as whole-tenant.
            return RolePolicy.legacySnapshot(caller, false);
        }
        return snapshot;
    }

    private void bindSnapshotAndContinue(
            PermissionSnapshot snapshot,
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain)
            throws ServletException, IOException {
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

    /**
     * The only routes a suspended tenant may still reach: the caller can learn their session, list tenants,
     * switch into an ACTIVE one, refresh CSRF and sign out. Everything else, platform administration included,
     * answers 403 until the tenant is resumed.
     */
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
