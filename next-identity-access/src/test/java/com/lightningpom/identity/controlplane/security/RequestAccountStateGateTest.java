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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.identity.MfaStore;
import com.lightningpom.core.identity.SessionAccountState;
import com.lightningpom.core.identity.SessionAccountStateStore;
import com.lightningpom.core.identity.UserAccount;
import com.lightningpom.core.identity.UserStore;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import com.lightningpom.core.security.SessionTokens;
import com.lightningpom.platform.controlplane.security.AccountSecurityPolicy;
import com.lightningpom.platform.controlplane.security.MfaEnrollmentGuard;
import com.lightningpom.platform.controlplane.security.OperatorSessionFilter;
import com.lightningpom.platform.controlplane.security.PasswordRotationGuard;
import com.lightningpom.platform.controlplane.security.RequestAccountState;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * The request's gate chain: one state read feeds the filter and both guards, and what that state says decides the
 * answer.
 *
 * <p>The counters are the point of the first test. Before the snapshot the filter read the session, the rotation
 * guard read the account and the MFA guard read the registration — three statements on a one-connection SQLite
 * pool. Here the account and registration mocks are handed to the guards' own use cases and then asserted to have
 * never been touched, while the state store is asserted to have been asked exactly once. A guard that fell back to
 * the live read would make that assertion red, not merely slower.
 *
 * <p>The other half is timeliness. The state is request-scoped and re-read on the next request, so a rotation that
 * completed between two requests, an eviction and a fresh enrollment all have to be visible immediately — those
 * are the semantics the guards existed for, and a request cache that outlived its request would quietly change
 * them.
 */
class RequestAccountStateGateTest {

    private static final UUID PERSON = UUID.fromString("00000000-0000-0000-0000-0000000000a2");
    private static final Principal CALLER =
            new Principal(PERSON.toString(), TenantId.STANDALONE, Set.of(Role.OPERATOR));
    private static final String RAW_TOKEN = "an-operator-token-the-filter-will-digest";
    private static final String DIGEST = SessionTokens.digestOf(RAW_TOKEN);

    private final SessionRegistry sessions = mock(SessionRegistry.class);
    private final SessionAccountStateStore accountStates = mock(SessionAccountStateStore.class);
    private final UserStore users = mock(UserStore.class);
    private final MfaStore registrations = mock(MfaStore.class);
    private final OperatorSessionFilter filter = new OperatorSessionFilter(sessions, accountStates, Clock.systemUTC());
    private final AccountSecurityPolicy accounts = new AccountSecurityPolicy(true, users, registrations);
    private final PasswordRotationGuard rotation = new PasswordRotationGuard(accounts);
    private final MfaEnrollmentGuard enrollment = new MfaEnrollmentGuard(accounts);

    @AfterEach
    void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void oneReadAnswersTheFilterAndBothGuards() throws Exception {
        SessionAccountState live = state(false, true, false, Instant.now());
        when(accountStates.findForSession(DIGEST, PERSON)).thenReturn(Optional.of(live));
        MockHttpServletRequest request = signedInRequest();
        StringBuilder reached = new StringBuilder();

        filter.doFilter(request, new MockHttpServletResponse(), guards(reached));

        assertEquals("guards", reached.toString(), "an up-to-date account passes both gates");
        verify(accountStates, times(1)).findForSession(DIGEST, PERSON);
        verify(sessions, never()).isLive(anyString());
        verifyNoInteractions(users, registrations);
        assertSame(live, RequestAccountState.find(request), "the guards read the filter's answer");
    }

    @Test
    void anEvictedSessionIsRevokedBeforeTheAccountIsRead() throws Exception {
        when(accountStates.findForSession(DIGEST, PERSON)).thenReturn(Optional.empty());
        MockHttpServletRequest request = signedInRequest();
        HttpSession session = request.getSession(false);

        filter.doFilter(request, new MockHttpServletResponse(), guards(new StringBuilder()));

        assertNull(
                SecurityContextHolder.getContext().getAuthentication(),
                "a cleared context is what makes AuthorizationFilter answer 401 on this same request");
        assertTrue(((MockHttpSession) session).isInvalid());
        verifyNoInteractions(users, registrations);
        verify(sessions, never()).touch(anyString(), any(Instant.class));
        verify(sessions, never()).isLive(anyString());
    }

    @Test
    void anAccountThatStillOwesARotationIsRefusedFromTheSnapshot() throws Exception {
        when(accountStates.findForSession(DIGEST, PERSON))
                .thenReturn(Optional.of(state(true, true, false, Instant.now())));
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(signedInRequest(), response, guards(new StringBuilder()));

        assertEquals(403, response.getStatus());
        assertTrue(response.getContentAsString().contains("PASSWORD_CHANGE_REQUIRED"));
        verifyNoInteractions(users);
    }

    @Test
    void aRequiredAccountWithoutASecondFactorIsConfinedFromTheSnapshot() throws Exception {
        when(accountStates.findForSession(DIGEST, PERSON))
                .thenReturn(Optional.of(state(false, false, false, Instant.now())));
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(signedInRequest(), response, guards(new StringBuilder()));

        assertEquals(403, response.getStatus());
        assertTrue(response.getContentAsString().contains("MFA_ENROLLMENT_REQUIRED"));
        verifyNoInteractions(registrations);
    }

    @Test
    void aPendingRegistrationDoesNotPassTheEnrollmentGate() throws Exception {
        when(accountStates.findForSession(DIGEST, PERSON))
                .thenReturn(Optional.of(state(false, false, true, Instant.now())));
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(signedInRequest(), response, guards(new StringBuilder()));

        assertEquals(403, response.getStatus(), "a half-finished enrollment is not a second factor");
        assertTrue(response.getContentAsString().contains("MFA_ENROLLMENT_REQUIRED"));
    }

    @Test
    void aStateThatSaysTheAccountIsGoneStillReadsAsAwaiting() throws Exception {
        when(accountStates.findForSession(DIGEST, PERSON))
                .thenReturn(Optional.of(new SessionAccountState(PERSON, false, false, false, false, Instant.now())));
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(signedInRequest(), response, guards(new StringBuilder()));

        assertEquals(403, response.getStatus());
        assertTrue(
                response.getContentAsString().contains("PASSWORD_CHANGE_REQUIRED"),
                "a session that outlived its account row must not be allowed work routes");
        verifyNoInteractions(users);
    }

    @Test
    void theNextRequestGetsAFreshAnswerRatherThanACachedOne() throws Exception {
        when(accountStates.findForSession(DIGEST, PERSON))
                .thenReturn(Optional.of(state(true, true, false, Instant.now())))
                .thenReturn(Optional.of(state(false, true, false, Instant.now())));

        MockHttpServletResponse first = new MockHttpServletResponse();
        filter.doFilter(signedInRequest(), first, guards(new StringBuilder()));
        assertEquals(403, first.getStatus());

        StringBuilder reached = new StringBuilder();
        MockHttpServletResponse second = new MockHttpServletResponse();
        filter.doFilter(signedInRequest(), second, guards(reached));

        assertEquals("guards", reached.toString(), "the rotation happened between the requests; the second sees it");
        verify(accountStates, times(2)).findForSession(DIGEST, PERSON);
        verifyNoInteractions(users, registrations);
    }

    @Test
    void activityIsWrittenOnlyWhenTheSnapshotSaysTheRowIsStale() throws Exception {
        when(accountStates.findForSession(DIGEST, PERSON))
                .thenReturn(Optional.of(state(false, true, false, Instant.now())));
        filter.doFilter(signedInRequest(), new MockHttpServletResponse(), guards(new StringBuilder()));
        verify(sessions, never()).touch(anyString(), any(Instant.class));

        Instant stale = Instant.now().minus(SessionRegistry.TOUCH_INTERVAL).minusSeconds(1);
        when(accountStates.findForSession(DIGEST, PERSON)).thenReturn(Optional.of(state(false, true, false, stale)));
        filter.doFilter(signedInRequest(), new MockHttpServletResponse(), guards(new StringBuilder()));

        ArgumentCaptor<Instant> touchedAt = ArgumentCaptor.forClass(Instant.class);
        verify(sessions, times(1)).touch(eq(DIGEST), touchedAt.capture());
        assertFalse(
                touchedAt.getValue().isBefore(stale.plus(SessionRegistry.TOUCH_INTERVAL)),
                "the stale row is touched with this request's clock");
    }

    @Test
    void aGuardWithoutARequestStateFallsBackToTheLiveRead() throws Exception {
        when(users.findById(PERSON))
                .thenReturn(
                        Optional.of(UserAccount.local(PERSON, "guarded.operator", "Guarded", "hash", Instant.now())));

        assertTrue(rotation.preHandle(signedInRequest(), new MockHttpServletResponse(), this));
        verify(users).findById(PERSON);
    }

    @Test
    void anExemptRouteDoesNotReadEitherStateOrAccount() throws Exception {
        MockHttpServletRequest request = signedInRequest();
        request.setRequestURI("/api/v1/session");

        assertTrue(rotation.preHandle(request, new MockHttpServletResponse(), this));
        assertTrue(enrollment.preHandle(request, new MockHttpServletResponse(), this));
        verifyNoInteractions(accountStates, users, registrations);
    }

    private FilterChain guards(StringBuilder reached) {
        return (servletRequest, servletResponse) -> {
            HttpServletRequest request = (HttpServletRequest) servletRequest;
            HttpServletResponse response = (HttpServletResponse) servletResponse;
            if (!rotation.preHandle(request, response, this)) {
                return;
            }
            if (!enrollment.preHandle(request, response, this)) {
                return;
            }
            reached.append("guards");
        };
    }

    private static MockHttpServletRequest signedInRequest() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/tenants");
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(SessionTokens.ATTRIBUTE, RAW_TOKEN);
        request.setSession(session);
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new UsernamePasswordAuthenticationToken(CALLER, null, List.of()));
        SecurityContextHolder.setContext(context);
        return request;
    }

    private static SessionAccountState state(
            boolean rotationRequired, boolean enrolled, boolean pending, Instant lastSeen) {
        return new SessionAccountState(PERSON, true, rotationRequired, enrolled, pending, lastSeen);
    }
}
