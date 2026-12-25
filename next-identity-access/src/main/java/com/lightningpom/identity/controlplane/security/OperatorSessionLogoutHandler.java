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

import com.lightningpom.core.port.SessionRegistry;
import com.lightningpom.core.security.SessionTokens;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.logout.LogoutHandler;

/**
 * Removes the registry row before Spring Security invalidates the session.
 *
 * <p>Registered with {@code logout.addLogoutHandler(...)}, which runs before the default
 * {@code SecurityContextLogoutHandler}; the token is read from the session while it is still there. Without this
 * the row would outlive the browser session and the online list would show a person who had just signed out.
 *
 * <p>Removal is idempotent: a session already evicted has no row, and logout still answers 204.
 */
public final class OperatorSessionLogoutHandler implements LogoutHandler {

    private final SessionRegistry sessions;

    public OperatorSessionLogoutHandler(SessionRegistry sessions) {
        this.sessions = sessions;
    }

    @Override
    public void logout(HttpServletRequest request, HttpServletResponse response, Authentication authentication) {
        HttpSession session = request.getSession(false);
        if (session == null) {
            return;
        }
        Object token = session.getAttribute(SessionTokens.ATTRIBUTE);
        if (token instanceof String raw && !raw.isBlank()) {
            sessions.remove(SessionTokens.digestOf(raw));
            session.removeAttribute(SessionTokens.ATTRIBUTE);
        }
    }
}
