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
package com.lightningpom.gateway.controlplane;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.SessionAccountState;
import com.lightningpom.core.identity.SessionAccountStateStore;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.SessionTokens;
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
 * The gateway-boundary authentication fixture: a session carrying a proved {@link Principal}, built directly
 * rather than through a sign-in route.
 *
 * <p>Sign-in belongs to the identity service now, so a gateway test cannot reach it through this process; what
 * these tests are about is everything after the session exists - the security chain reading it, the permission
 * binding, the actuator and static mappings. The session is therefore written the way
 * {@code OperatorSessionEstablisher} writes it, and the real {@link HttpSessionSecurityContextRepository} reads
 * it exactly as it would read the shared store's row in a running deployment.
 */
final class GatewayBoundaryAuth {

    private GatewayBoundaryAuth() {}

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

    /**
     * The edge gates read identity over its internal door in a running deployment; these suites boot only this
     * process, so the same two answers come from fakes. Liveness is the one identity fact not derivable here, and
     * the revocation semantics themselves are asserted by identity's {@code ClusterSessionStoreTest}.
     */
    @TestConfiguration
    public static class TestAuth {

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
                public List<com.lightningpom.core.port.SessionRegistry.Session> listInTenant(
                        TenantId tenant, Instant activeSince) {
                    throw readOnly();
                }

                @Override
                public int deleteStale(Instant before) {
                    throw readOnly();
                }

                private static UnsupportedOperationException readOnly() {
                    return new UnsupportedOperationException("the gateway boundary fixtures only prove liveness");
                }
            };
        }

        /** A present, settled account: nothing owes a password change and no second factor is demanded. */
        @Bean
        @Primary
        SessionAccountStateStore gatewayTestAccountStates() {
            return (digest, userId) ->
                    Optional.of(new SessionAccountState(userId, true, false, false, false, Instant.now()));
        }
    }
}
