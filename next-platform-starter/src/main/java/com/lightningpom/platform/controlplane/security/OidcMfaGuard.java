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

import com.lightningpom.core.security.Principal;
import com.lightningpom.platform.controlplane.error.ErrorView;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.util.Set;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.HandlerInterceptor;
import tools.jackson.databind.json.JsonMapper;

/**
 * Confines an OIDC session that still owes its second factor to the routes that can settle it.
 *
 * <p>Password login proves the factor before a session exists, so it answers {@code MFA_REQUIRED} and the browser
 * re-submits. OIDC cannot re-submit anything: the browser comes back with an assertion, not a password. The
 * session is therefore real but restricted - the same shape {@code MfaEnrollmentGuard} uses - until
 * {@code POST /api/v1/session/mfa/verify} proves the code.
 *
 * <p>The marker is a session attribute, not a Principal field: it describes this browser's unfinished sign-in, and
 * a second tab that signed in completely must not inherit it. The allow-list is exact paths for the same reason as
 * the other two guards: a route added later is refused by default.
 */
public final class OidcMfaGuard implements HandlerInterceptor {

    /** Present from the callback until the code is proved, or the session ends. */
    public static final String PENDING_ATTRIBUTE = "lightningpom.oidc.mfa.pending";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final Set<String> EXEMPT = Set.of(
            "/api/v1/session",
            "/api/v1/session/mfa",
            "/api/v1/session/mfa/verify",
            "/api/v1/session/password",
            "/api/v1/csrf",
            "/api/v1/login",
            "/api/v1/logout",
            "/api/v1/me/events",
            "/actuator/health");

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication != null && authentication.getPrincipal() instanceof Principal)) {
            return true;
        }
        HttpSession session = request.getSession(false);
        if (session == null || session.getAttribute(PENDING_ATTRIBUTE) == null) {
            return true;
        }
        String uri = request.getRequestURI();
        if (uri == null || !uri.startsWith("/api/") || EXEMPT.contains(uri)) {
            return true;
        }

        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("application/json");
        response.getWriter()
                .write(JSON.writeValueAsString(new ErrorView(
                        "this sign-in still owes its second factor; POST /api/v1/session/mfa/verify with the"
                                + " six-digit code. The session exists, but only the routes that can settle the factor"
                                + " are reachable until it is proved.",
                        "MFA_VERIFICATION_REQUIRED")));
        return false;
    }
}
