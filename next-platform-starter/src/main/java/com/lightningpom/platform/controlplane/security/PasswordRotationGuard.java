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
import java.io.IOException;
import java.util.Set;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.HandlerInterceptor;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stops an account whose password is still the one somebody else typed from doing anything but change it.
 *
 * <p>An administrator can choose a new account's first secret; without this, that secret would be
 * permanent and every such account would keep a password a third party knows for life. A session is enough to
 * get here — the point of refusing everything else is not to hide anything from the person who signed in, it is
 * to make "keep using the password your administrator set" not an option.
 *
 * <p>The rule is an allow-list, not a block-list: on a block-list every route added later is reachable with an
 * unfinished credential until somebody remembers to add it there, which is the same failure the operator API
 * already refuses at the authorization layer. Exempt are the routes needed to fix the state (read who you are,
 * change the password, get the CSRF token the change needs), the ones that create or end the session, and the
 * machine routes — an agent authenticates with a key and has no password to rotate, so gating those would
 * punish a machine because its operator has not changed their own secret.
 *
 * <p>The answer is 403 with a body naming what to do. "Authenticated and still refused" is what 403 means, and
 * a client that cannot read the reason will retry the same request forever.
 *
 * <p>It reads the account state the session filter attached; see {@link RequestAccountState}.
 */
public final class PasswordRotationGuard implements HandlerInterceptor {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** Exact paths, not patterns: this list is the whole surface reachable with an unfinished credential. */
    private static final Set<String> EXEMPT = Set.of(
            "/api/v1/session",
            "/api/v1/session/password",
            "/api/v1/session/mfa/verify",
            "/api/v1/csrf",
            "/api/v1/login",
            "/api/v1/logout",
            // The trail about this account, which is how an operator learns who moved the password. It
            // names no other account because the scope is the caller's own id, so refusing it here would only
            // hide the explanation of the refusal that sent them to this screen.
            "/api/v1/me/events",
            // The permission snapshot the shell needs before it can even draw the password screen; it
            // names only the caller, so it is as safe here as the own trail above.
            "/api/v1/me/permissions",
            "/api/v1/agent/enrollment",
            "/api/v1/agent/session",
            // B2: an MCP client is a machine principal with a bearer token, not an account whose first
            // password an administrator typed. It has no password to rotate, so gating it here would only
            // punish the operator who owns the client.
            "/api/v1/mcp",
            "/actuator/health");

    private final AccountSecurityPolicy accounts;

    public PasswordRotationGuard(AccountSecurityPolicy accounts) {
        this.accounts = accounts;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication != null && authentication.getPrincipal() instanceof Principal caller)) {
            // Anonymous or machine-authenticated: the security filter chain has already decided what is
            // reachable without a session, and this guard has nothing to say about those requests.
            return true;
        }
        if (EXEMPT.contains(request.getRequestURI())) {
            return true;
        }
        // The filter already read the session, the rotation flag and the MFA registration in one statement and
        // attached it to this request; asking the account store again would be the second read this guard exists
        // to remove. A missing attribute means the filter did not run in this chain, and the live read is then the
        // only honest answer left.
        boolean stillAwaiting = accounts.passwordChangeStillRequired(caller, RequestAccountState.find(request));
        if (!stillAwaiting) {
            return true;
        }

        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("application/json");
        // Written through the same record the advice and the security chain use: this used to be a hand-built
        // JSON string, which meant the error body had three owners and a field added to two of them quietly
        // left this route behind.
        response.getWriter()
                .write(JSON.writeValueAsString(new ErrorView(
                        "this account's password is still the one an administrator chose; POST"
                                + " /api/v1/session/password before using anything else. The session itself is still valid"
                                + " - only work routes are refused until the password is replaced.",
                        "PASSWORD_CHANGE_REQUIRED")));
        return false;
    }
}
