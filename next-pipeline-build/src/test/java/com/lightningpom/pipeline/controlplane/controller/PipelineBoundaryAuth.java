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
package com.lightningpom.pipeline.controlplane.controller;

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
 * A signed-in operator for this service's web slice, stated at the boundary.
 *
 * <p>Sign-in belongs to the identity service; this process has no such route and should not pretend otherwise.
 * What these suites are about is pipelines, so they write the caller the way the access gateway delivers one -
 * a session holding a proved principal - and the real authentication path stays covered by identity's own suite.
 */
final class PipelineBoundaryAuth {

    private PipelineBoundaryAuth() {}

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

    /**
     * The caller a suite names by login: the role follows the name so a suite can have an owner, an operator and a
     * viewer without provisioning three accounts. Ids are stable per name, which keeps row-scope answers repeatable.
     */
    static MockHttpSession sessionFor(String loginName) {
        String lower = loginName.toLowerCase();
        Role role = lower.contains("viewer") || lower.contains("observer")
                ? Role.OBSERVER
                : lower.contains("operator") ? Role.OPERATOR : Role.OWNER;
        return session(idFor(loginName), TenantId.STANDALONE, role);
    }

    /** The stable account id a named login stands for, so a seeded row and its session agree. */
    static UUID idFor(String loginName) {
        return UUID.nameUUIDFromBytes(loginName.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    /** Choosing another tenant changes which one the caller stands in, nothing else. */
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
