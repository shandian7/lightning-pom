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
package com.lightningpom.contract.support;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.SessionAccountState;
import com.lightningpom.core.identity.SessionAccountStateStore;
import com.lightningpom.core.identity.TenantStore;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.security.PermissionResolver;
import com.lightningpom.core.security.PermissionSnapshot;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.SessionTokens;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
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
 * Operator sessions stated at the service boundary for the split web-slice suites that live in this module.
 *
 * <p>Sign-in is identity-access's route; an asset or pipeline process has no such route and must not pretend to
 * serve one. These suites verify their own HTTP surfaces, so they write the caller the way the access gateway
 * delivers one - a session holding a proved {@link Principal} - while the real login chain stays covered by
 * identity's own suite and {@code GatewayLoginChainIT}.
 */
public final class ContractBoundaryAuth {

    private ContractBoundaryAuth() {}

    /** The caller a suite names by login: the role follows the name, as in the owning services' own fixtures. */
    public static MockHttpSession sessionFor(String loginName) {
        String lower = loginName.toLowerCase();
        Role role = lower.contains("viewer") || lower.contains("observer")
                ? Role.OBSERVER
                : lower.contains("operator") ? Role.OPERATOR : Role.OWNER;
        return session(idFor(loginName), TenantId.STANDALONE, role);
    }

    /** A stable account id so a seeded row and its session agree across runs. */
    public static UUID idFor(String loginName) {
        return UUID.nameUUIDFromBytes(loginName.getBytes(StandardCharsets.UTF_8));
    }

    public static MockHttpSession session(UUID userId, TenantId tenant, Role... roles) {
        return session(new Principal(userId.toString(), tenant, Set.of(roles)));
    }

    public static MockHttpSession session(Principal caller) {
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

    /**
     * The two peer answers a single-service slice would otherwise ask identity for. Dynamic role rows and tenant
     * registries belong to identity's own suites; here they are stated so the slice needs no running peer.
     */
    @TestConfiguration(proxyBeanMethods = false)
    public static class TestAuth {

        @Bean
        @Primary
        PermissionResolver contractTestPermissionResolver() {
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

        @Bean
        @Primary
        TenantStore contractTestTenantStore() {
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

    /**
     * The gateway's own boundary answers. In a running deployment the edge asks identity over its internal
     * door whether a session digest is still live and what account gates apply; a gateway-only slice states
     * both so the operator routes can be exercised without pretending to own sign-in.
     */
    @TestConfiguration(proxyBeanMethods = false)
    public static class GatewayTestAuth {

        @Bean
        @Primary
        SessionRegistry gatewayTestSessionRegistry() {
            return new SessionRegistry() {
                @Override
                public boolean isLive(String digest) {
                    return true;
                }

                @Override
                public void touch(String digest, Instant now) {}

                @Override
                public void register(UUID id, UUID userId, TenantId tenant, String digest, Instant now) {
                    throw readOnly();
                }

                @Override
                public void move(String digest, TenantId tenant, Instant now) {
                    throw readOnly();
                }

                @Override
                public void remove(String digest) {
                    throw readOnly();
                }

                @Override
                public int removeInTenant(UUID sessionId, TenantId tenant) {
                    throw readOnly();
                }

                @Override
                public int revokeAll(UUID userId) {
                    throw readOnly();
                }

                @Override
                public int revokeAllExcept(UUID userId, String digest) {
                    throw readOnly();
                }

                @Override
                public int revokeInTenant(UUID userId, TenantId tenant) {
                    throw readOnly();
                }

                @Override
                public int revokeTenant(TenantId tenant) {
                    throw readOnly();
                }

                @Override
                public List<Session> listInTenant(TenantId tenant, Instant activeSince) {
                    throw readOnly();
                }

                @Override
                public int deleteStale(Instant before) {
                    throw readOnly();
                }

                private UnsupportedOperationException readOnly() {
                    return new UnsupportedOperationException("the gateway boundary fixtures only prove liveness");
                }
            };
        }

        @Bean
        @Primary
        SessionAccountStateStore gatewayTestAccountStates() {
            return (digest, userId) ->
                    Optional.of(new SessionAccountState(userId, true, false, false, false, Instant.now()));
        }
    }
}
