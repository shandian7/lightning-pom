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
package com.lightningpom.observability.controlplane.controller;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import java.util.Set;
import java.util.UUID;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;

/**
 * A signed-in operator for this service's web slice, built at the boundary rather than through a sign-in route.
 *
 * <p>Signing in is the identity service's route now, and this process deliberately has none: its routes are
 * reached through the access gateway, which authenticated the caller already. These suites are about alerting,
 * not about authentication, so they state the caller directly - the same session shape the real chain reads -
 * and the real session path is asserted where it belongs, in identity's own suite.
 */
final class ObservabilityBoundaryAuth {

    private ObservabilityBoundaryAuth() {}

    static MockHttpSession session(UUID userId, TenantId tenant, Role... roles) {
        Principal caller = new Principal(userId.toString(), tenant, Set.of(roles));
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new UsernamePasswordAuthenticationToken(
                caller,
                "n/a",
                caller.roles().stream()
                        .map(role -> new SimpleGrantedAuthority("ROLE_" + role.name()))
                        .toList()));
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
        return session;
    }

    /** Moves an existing session to another tenant, which is what choosing a tenant means to the caller. */
    static void select(MockHttpSession session, TenantId tenant) {
        SecurityContext current = (SecurityContext)
                session.getAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY);
        Principal caller = (Principal) current.getAuthentication().getPrincipal();
        Principal switched = new Principal(caller.id(), tenant, caller.roles());
        SecurityContext next = SecurityContextHolder.createEmptyContext();
        next.setAuthentication(new UsernamePasswordAuthenticationToken(
                switched,
                "n/a",
                switched.roles().stream()
                        .map(role -> new SimpleGrantedAuthority("ROLE_" + role.name()))
                        .toList()));
        session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, next);
    }
}
