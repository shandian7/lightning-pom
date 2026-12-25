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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.identity.core.usecase.RecordOperatorLoginUseCase;
import com.lightningpom.platform.controlplane.security.OidcMfaGuard;
import java.time.Clock;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.context.SecurityContextRepository;

/**
 * The pending-second-factor marker belongs to one sign-in, not to the browser.
 *
 * <p>{@code changeSessionId} keeps attributes, so a session that started an OIDC sign-in and stopped at the code
 * card used to carry the marker into a later, complete password sign-in. That session was then confined to the
 * verify routes although both factors had been proved. Every establishment now states the answer.
 */
class OperatorSessionEstablisherTest {

    @Test
    void aCompleteSignInClearsAPendingMarkerLeftByAnEarlierOidcAttempt() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.getSession().setAttribute(OidcMfaGuard.PENDING_ATTRIBUTE, Boolean.TRUE);

        establisher().establish(authenticated(), "127.0.0.1", null, false, request, new MockHttpServletResponse());

        assertNull(
                request.getSession().getAttribute(OidcMfaGuard.PENDING_ATTRIBUTE),
                "a proved password login is not still waiting for a code");
    }

    @Test
    void anOidcSignInThatOwesItsCodeSetsTheMarkerItself() {
        MockHttpServletRequest request = new MockHttpServletRequest();

        establisher().establish(authenticated(), "127.0.0.1", "oidc", true, request, new MockHttpServletResponse());

        assertEquals(
                Boolean.TRUE,
                request.getSession().getAttribute(OidcMfaGuard.PENDING_ATTRIBUTE),
                "the transport no longer has to remember to set it after the fact");
    }

    private static OperatorSessionEstablisher establisher() {
        return new OperatorSessionEstablisher(
                mock(SecurityContextRepository.class), mock(RecordOperatorLoginUseCase.class), Clock.systemUTC());
    }

    private static Authentication authenticated() {
        Principal principal = new Principal("u-1", TenantId.STANDALONE, Set.of(Role.OBSERVER));
        return UsernamePasswordAuthenticationToken.authenticated(principal, null, Set.of());
    }
}
