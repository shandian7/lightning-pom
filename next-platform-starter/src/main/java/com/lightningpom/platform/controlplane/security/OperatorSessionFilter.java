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

import com.lightningpom.core.identity.SessionAccountState;
import com.lightningpom.core.identity.SessionAccountStateStore;
import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.SessionTokens;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Checks that the session's registry row still exists before the request reaches an authorization decision, and
 * loads the account facts the two request gates behind it read.
 *
 * <p>The order is the point: this filter is added <em>before</em> {@code AuthorizationFilter}, not right after
 * the security context is loaded. A revoked session may still be carrying a CSRF token and a login form, and
 * refusing the request at the entry point would make signing in again impossible from the same browser. Clearing
 * the context and letting the chain continue means the public paths stay reachable while every protected path is
 * refused by the existing entry point with the existing JSON shape.
 *
 * <p><b>One read per request, not three.</b> The registry check, the account's rotation flag and its second-factor
 * registration used to be three reads: this filter's, then one each inside {@link PasswordRotationGuard} and
 * {@link MfaEnrollmentGuard}. {@link SessionAccountStateStore} answers all three in one join; this filter loads it
 * once and attaches it to the request, and the two guards read that attached answer instead of asking again. The
 * answer is never held beyond this request, which is what keeps eviction, a reset password and a confirmed
 * enrollment visible at the next one.
 *
 * <p>A session with a {@link Principal} but no token is treated as revoked. That is the state a session created
 * before the registry existed would be in, and the safe reading is that nobody can vouch for it. The same reading
 * covers a live row whose account is not the principal's: the lookup binds the digest to the caller's id, so it
 * answers nothing and the session is revoked rather than decided from somebody else's account.
 *
 * <p>Activity is still recorded at most once a minute. The snapshot carries the last-seen value, so a session
 * inside the window does not issue the no-op update at all; when it is outside, the same conditional update as
 * before runs, so two racing requests still write once.
 */
public final class OperatorSessionFilter extends OncePerRequestFilter {

    private final SessionRegistry sessions;
    private final SessionAccountStateStore accountStates;
    private final Clock clock;

    public OperatorSessionFilter(SessionRegistry sessions, SessionAccountStateStore accountStates, Clock clock) {
        this.sessions = sessions;
        this.accountStates = accountStates;
        this.clock = clock;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        HttpSession session = request.getSession(false);
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (session != null && authentication != null && authentication.getPrincipal() instanceof Principal caller) {
            Object token = session.getAttribute(SessionTokens.ATTRIBUTE);
            if (token instanceof String raw && !raw.isBlank()) {
                String digest = SessionTokens.digestOf(raw);
                // The account id is part of the predicate: a row found by the digest alone could answer for a
                // principal it does not name, and the guards would then decide from somebody else's account.
                SessionAccountState state =
                        accountStates.findForSession(digest, caller.userId()).orElse(null);
                if (state != null) {
                    RequestAccountState.attach(request, state);
                    touchIfStale(digest, state);
                } else {
                    revoke(session);
                }
            } else {
                // A principal with no registry token cannot be checked, so it is not allowed to continue as if
                // it had been. The next login writes a token; this request is treated as signed out.
                revoke(session);
            }
        }
        chain.doFilter(request, response);
    }

    /** Records activity, but only when the snapshot says the row is older than the once-a-minute window. */
    private void touchIfStale(String digest, SessionAccountState state) {
        Instant now = clock.instant();
        if (state.lastSeenAt().isBefore(now.minus(SessionRegistry.TOUCH_INTERVAL))) {
            sessions.touch(digest, now);
        }
    }

    private static void revoke(HttpSession session) {
        SecurityContextHolder.clearContext();
        try {
            session.invalidate();
        } catch (IllegalStateException bestEffortFailure) {
            // Two concurrent requests both noticed the eviction; the second one has nothing left to invalidate.

            System.getLogger(OperatorSessionFilter.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }
}
