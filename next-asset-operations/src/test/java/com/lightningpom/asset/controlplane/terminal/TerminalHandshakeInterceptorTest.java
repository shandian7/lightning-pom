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
package com.lightningpom.asset.controlplane.terminal;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.security.Principal;
import com.lightningpom.core.security.Role;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class TerminalHandshakeInterceptorTest {

    private final TerminalHandshakeInterceptor interceptor = new TerminalHandshakeInterceptor();
    private final UUID assetId = UUID.randomUUID();
    private final Principal owner = new Principal("u-owner", TenantId.STANDALONE, Set.of(Role.OWNER));

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void aSameOriginHandshakeIsAccepted() {
        authenticate();

        assertTrue(handshake("http://127.0.0.1:18081", terminalPath()));
    }

    @Test
    void aCrossOriginHandshakeIsRefused() {
        authenticate();

        assertFalse(handshake("http://evil.example", terminalPath()));
    }

    @Test
    void aMissingOriginIsAllowedForNonBrowserClients() {
        authenticate();

        assertTrue(handshake(null, terminalPath()));
    }

    @Test
    void anUnauthenticatedHandshakeIsRefused() {
        assertFalse(handshake("http://127.0.0.1:18081", terminalPath()));
    }

    @Test
    void aPathThatIsNotTheTerminalRouteIsRefused() {
        authenticate();

        assertFalse(handshake("http://127.0.0.1:18081", "/api/v1/assets/" + assetId + "/other"));
    }

    private String terminalPath() {
        return "/api/v1/assets/" + assetId + "/terminal";
    }

    private boolean handshake(String origin, String path) {
        MockHttpServletRequest servlet = new MockHttpServletRequest("GET", path);
        servlet.setScheme("http");
        servlet.setServerName("127.0.0.1");
        servlet.setServerPort(18081);
        servlet.addHeader("Host", "127.0.0.1:18081");
        if (origin != null) {
            servlet.addHeader("Origin", origin);
        }
        Map<String, Object> attributes = new HashMap<>();
        return interceptor.beforeHandshake(
                        new ServletServerHttpRequest(servlet),
                        new ServletServerHttpResponse(new MockHttpServletResponse()),
                        null,
                        attributes)
                && attributes.containsKey(TerminalWebSocketHandler.ASSET_ATTRIBUTE)
                && attributes.containsKey(TerminalWebSocketHandler.PRINCIPAL_ATTRIBUTE);
    }

    private void authenticate() {
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(owner, null, List.of()));
    }
}
