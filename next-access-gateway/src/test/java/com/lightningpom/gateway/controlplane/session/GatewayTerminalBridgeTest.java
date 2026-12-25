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
package com.lightningpom.gateway.controlplane.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.net.URI;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.WebSocketClient;

/**
 * The bridge's own gate: a present {@code Origin} has to be this host.
 *
 * <p>The browser's origin is checked here rather than forwarded, because the asset service would compare it with
 * its internal host and refuse a page that is perfectly same-origin with the console. This is the decision that
 * stands in for the downstream handshake's, so it is the one worth pinning - the frame forwarding itself is a
 * plain two-way copy covered by the socket suites.
 */
class GatewayTerminalBridgeTest {

    private final WebSocketClient downstream = mock(WebSocketClient.class);
    private final GatewayTerminalBridge bridge = new GatewayTerminalBridge(downstream, "http://asset-operations:8080");

    @Test
    void anOriginNamingThisHostAndPortIsAccepted() {
        assertTrue(GatewayTerminalBridge.sameOrigin("https://console.example.com", "console.example.com:443"));
        assertTrue(GatewayTerminalBridge.sameOrigin("http://127.0.0.1:18081", "127.0.0.1:18081"));
    }

    @Test
    void anotherHostOrPortIsRefused() {
        assertFalse(
                GatewayTerminalBridge.sameOrigin("https://evil.example.com", "console.example.com"),
                "a cross-site origin must not be bridged");
        assertFalse(
                GatewayTerminalBridge.sameOrigin("https://console.example.com:8443", "console.example.com:443"),
                "an origin on another port is another site");
    }

    @Test
    void aMissingOriginIsAllowedButAMalformedOneIsNot() {
        assertTrue(GatewayTerminalBridge.sameOrigin(null, "console.example.com"), "a non-browser client sends none");
        assertFalse(GatewayTerminalBridge.sameOrigin("not a uri", "console.example.com"));
    }

    /** The refusal happens before any downstream socket is opened: nothing is proxied for a refused handshake. */
    @Test
    void aCrossSiteHandshakeIsClosedWithoutOpeningTheDownstreamSocket() throws Exception {
        WebSocketSession browser = browser("https://evil.example.com", "console.example.com");

        bridge.afterConnectionEstablished(browser);

        verify(browser).close(any(CloseStatus.class));
        verify(downstream, never())
                .execute(
                        any(org.springframework.web.socket.WebSocketHandler.class),
                        any(WebSocketHttpHeaders.class),
                        any(URI.class));
    }

    /** The service URL is HTTP; the downstream upgrade must use the ws scheme rather than inherit http. */
    @Test
    void anHttpDownstreamBaseIsUpgradedToTheWebSocketScheme() throws Exception {
        WebSocketSession browser = browser("http://console.example.com", "console.example.com");

        bridge.afterConnectionEstablished(browser);

        ArgumentCaptor<URI> target = ArgumentCaptor.forClass(URI.class);
        verify(downstream)
                .execute(
                        any(org.springframework.web.socket.WebSocketHandler.class),
                        any(WebSocketHttpHeaders.class),
                        target.capture());
        assertEquals("ws", target.getValue().getScheme());
        assertEquals("asset-operations", target.getValue().getHost());
        assertEquals(8080, target.getValue().getPort());
    }

    private static WebSocketSession browser(String origin, String host) {
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getUri()).thenReturn(URI.create("ws://console.example.com/api/v1/assets/abc/terminal?ticket=t"));
        WebSocketHttpHeaders headers = new WebSocketHttpHeaders();
        headers.setOrigin(origin);
        headers.add("Host", host);
        when(session.getHandshakeHeaders()).thenReturn(headers);
        when(session.isOpen()).thenReturn(true);
        return session;
    }
}
