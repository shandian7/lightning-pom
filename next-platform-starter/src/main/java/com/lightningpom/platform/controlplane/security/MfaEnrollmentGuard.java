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
import com.lightningpom.core.security.Principal;
import com.lightningpom.platform.controlplane.error.ErrorView;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Set;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.HandlerInterceptor;
import tools.jackson.databind.json.JsonMapper;

/**
 * Confines a session whose roles require a second factor but which has none to the routes that can fix that.
 *
 * <p>The rule is an allow-list for the same reason {@code PasswordRotationGuard}'s is: a new work route added
 * later must be refused by default. It runs after the password guard, so the two states have an order - a person
 * who owes both sees the password screen first, and the MFA routes are deliberately not on that guard's list.
 *
 * <p>It asks the live status rather than a Principal flag. A person promoted to OPERATOR while signed in becomes
 * subject to this from their next request, and an OWNER who has just enrolled stops being subject to it without
 * signing in again.
 *
 * <p>The status comes from the request's {@link SessionAccountState} when the session filter attached one — the
 * registration row was fetched in the same statement that proved the session live — and from a live read when the
 * guard runs without that filter. {@link AccountSecurityPolicy} answers both shapes, so the enrollment rule has one
 * owner.
 */
public final class MfaEnrollmentGuard implements HandlerInterceptor {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final Set<String> EXEMPT = Set.of(
            "/api/v1/session",
            "/api/v1/session/mfa",
            "/api/v1/session/mfa/enroll",
            "/api/v1/session/mfa/activate",
            "/api/v1/session/mfa/verify",
            "/api/v1/session/password",
            "/api/v1/csrf",
            "/api/v1/login",
            "/api/v1/logout",
            "/api/v1/me/events",
            "/api/v1/agent/enrollment",
            "/api/v1/agent/session",
            // B2: an MCP client authenticates with a bearer token and has no account to enrol a second
            // factor for. The client row already names the role the token may exercise.
            "/api/v1/mcp",
            "/actuator/health");

    private final AccountSecurityPolicy accounts;

    public MfaEnrollmentGuard(AccountSecurityPolicy accounts) {
        this.accounts = accounts;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication != null && authentication.getPrincipal() instanceof Principal caller)) {
            return true;
        }
        if (EXEMPT.contains(request.getRequestURI())) {
            return true;
        }
        if (!accounts.mfaEnrollmentStillRequired(caller, RequestAccountState.find(request))) {
            return true;
        }

        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("application/json");
        response.getWriter()
                .write(JSON.writeValueAsString(new ErrorView(
                        "this account's roles require a second factor; POST /api/v1/session/mfa/enroll and"
                                + " confirm a code before using anything else. The session itself is still valid -"
                                + " only work routes are refused until the authenticator is confirmed.",
                        "MFA_ENROLLMENT_REQUIRED")));
        return false;
    }
}
