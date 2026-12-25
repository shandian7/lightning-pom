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
package com.lightningpom.asset.controlplane.controller;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.security.PermissionResolver;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.SessionTokens;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;

/**
 * The asset-boundary authentication fixture: a session carrying a proved {@link Principal} and its
 * roles, built directly rather than through identity's login routes.
 *
 * <p>The asset service does not own sign-in or tenant selection; these tests exercise its own routes,
 * so they stand in for the identity service at the session boundary. The two stubs below answer the
 * permission and tenant questions the request chain asks without reaching a peer service.
 */
final class AssetBoundaryAuth {

    private AssetBoundaryAuth() {}

    static MockHttpSession session(Role... roles) {
        return session(TenantId.STANDALONE, roles);
    }

    static MockHttpSession session(TenantId tenant, Role... roles) {
        return session(new Principal(UUID.randomUUID().toString(), tenant, Set.of(roles)));
    }

    static MockHttpSession session(Principal caller) {
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new UsernamePasswordAuthenticationToken(
                caller,
                "n/a",
                caller.roles().stream()
                        .map(role -> new SimpleGrantedAuthority("ROLE_" + role.name()))
                        .toList()));
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY, context);
        session.setAttribute(SessionTokens.ATTRIBUTE, SessionTokens.mint());
        return session;
    }

    @TestConfiguration
    static class TestAuth {

        /** No dynamic role rows exist in this service's test database; the chain falls back to legacy grants. */
        @Bean
        @Primary
        PermissionResolver assetTestPermissionResolver() {
            return new PermissionResolver() {
                @Override
                public PermissionSnapshot resolve(TenantId tenant, String userId) {
                    return PermissionSnapshot.empty();
                }

                @Override
                public boolean isManaged(TenantId tenant, String userId) {
                    return false;
                }
            };
        }

        /** Every tenant is active in these tests; no tenant registry call is needed. */
        @Bean
        @Primary
        TenantStore assetTestTenantStore() {
            return new TenantStore() {
                @Override
                public void create(TenantId tenant, String displayName, Instant at) {}

                @Override
                public Optional<String> displayNameOf(TenantId tenant) {
                    return Optional.empty();
                }
            };
        }
    }
}
