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
package com.lightningpom.platform.controlplane.security;

import com.lightningpom.core.identity.TenantStatus;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.security.PermissionContext;
import com.lightningpom.core.security.PermissionResolver;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.RolePolicy;
import com.lightningpom.platform.controlplane.audit.AuditSourceAddress;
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
        // The peer address is bound before authentication is looked at: a sign-in has no Principal yet and
        // still needs its address recorded, and every operation event written under this request inherits it.
        String source = AuditSourceAddress.sanitize(request.getRemoteAddr());
        try {
            AuditSourceAddress.callChecked(source, () -> {
                chain(request, response, filterChain);
                return null;
            });
        } catch (ServletException | IOException | RuntimeException documented) {
            throw documented;
        } catch (Exception unexpected) {
            throw new IllegalStateException("the filter chain failed unexpectedly", unexpected);
        }
    }

    private void chain(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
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
