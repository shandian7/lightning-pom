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

import java.io.IOException;
import java.net.URI;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.WebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

/**
 * Bridges the operator's terminal socket to the asset service that owns the SSH session.
 *
 * <p>The console opens one socket at {@code window.location.host}, which is this process; the terminal itself -
 * the registry, the host keys and the SSH connection - lives in asset-operations. Rather than moving that whole
 * domain to the edge, the frames cross it: this handler opens a second socket downstream and forwards every text
 * frame in both directions, so the browser never learns there are two hops.
 *
 * <p>The browser's {@code Origin} is checked here rather than forwarded, because the downstream handshake would
 * otherwise compare it with the asset service's internal host and refuse a perfectly same-origin page. Checking it
 * against the {@code Host} the browser actually addressed keeps the cross-site WebSocket-hijacking defence where
 * the browser can reach it; the downstream socket carries no {@code Origin}, and the session cookie plus the
 * single-use ticket are what prove who is asking.
 */
@Component
public final class GatewayTerminalBridge extends TextWebSocketHandler {

    private final WebSocketClient downstream;
    private final String assetBaseUrl;
    private final Map<String, WebSocketSession> upstream = new ConcurrentHashMap<>();

    public GatewayTerminalBridge(
            WebSocketClient downstream,
            @Value("${lightningpom.remote.asset-operations.url:http://127.0.0.1:18083}") String assetBaseUrl) {
        this.downstream = downstream;
        this.assetBaseUrl = webSocketBase(assetBaseUrl);
    }

    /**
     * The configured downstream address is the asset service's HTTP base URL; Spring's WebSocketClient
     * requires an explicit ws/wss scheme for the upgrade, and rejects {@code http} with "Invalid scheme".
     */
    private static String webSocketBase(String base) {
        if (base.startsWith("http://")) {
            return "ws://" + base.substring("http://".length());
        }
        if (base.startsWith("https://")) {
            return "wss://" + base.substring("https://".length());
        }
        return base;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession browser) {
        URI uri = browser.getUri();
        String host = browser.getHandshakeHeaders().getFirst(HttpHeaders.HOST);
        String origin = browser.getHandshakeHeaders().getOrigin();
        if (uri == null || host == null || !sameOrigin(origin, host)) {
            close(browser, CloseStatus.POLICY_VIOLATION);
            return;
        }

        WebSocketHttpHeaders headers = new WebSocketHttpHeaders();
        String cookie = browser.getHandshakeHeaders().getFirst(HttpHeaders.COOKIE);
        if (cookie != null && !cookie.isBlank()) {
            headers.add(HttpHeaders.COOKIE, cookie);
        }
        String agent = browser.getHandshakeHeaders().getFirst(HttpHeaders.USER_AGENT);
        if (agent != null && !agent.isBlank()) {
            headers.add(HttpHeaders.USER_AGENT, agent);
        }
        String target = assetBaseUrl + uri.getPath() + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
        downstream
                .execute(new UpstreamBridge(browser), headers, URI.create(target))
                .whenComplete((socket, failure) -> {
                    if (failure != null || socket == null) {
                        close(browser, CloseStatus.SERVICE_RESTARTED);
                        return;
                    }
                    upstream.put(browser.getId(), socket);
                });
    }

    // PMD.CloseResource: the downstream socket is borrowed from the bridge's map; afterConnectionClosed and
    // UpstreamBridge own closing it.
    @SuppressWarnings("PMD.CloseResource")
    @Override
    protected void handleTextMessage(WebSocketSession browser, TextMessage message) throws Exception {
        WebSocketSession socket = upstream.get(browser.getId());
        if (socket == null || !socket.isOpen()) {
            return;
        }
        socket.sendMessage(message);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession browser, CloseStatus status) {
        close(upstream.remove(browser.getId()), status);
    }

    /** The downstream half of one bridge: frames flow down to the browser, and its close ends the hop. */
    private final class UpstreamBridge extends TextWebSocketHandler {

        private final WebSocketSession browser;

        private UpstreamBridge(WebSocketSession browser) {
            this.browser = browser;
        }

        @Override
        protected void handleTextMessage(WebSocketSession transport, TextMessage message) throws Exception {
            if (browser.isOpen()) {
                browser.sendMessage(message);
            }
        }

        @Override
        public void afterConnectionClosed(WebSocketSession transport, CloseStatus status) {
            close(browser, status);
        }

        @Override
        public void handleTransportError(WebSocketSession transport, Throwable exception) {
            close(browser, CloseStatus.SERVICE_RESTARTED);
        }
    }

    /**
     * Same rule the asset service applies to its own handshake: a present {@code Origin} has to name this host
     * and port. A missing one is allowed - a non-browser client has no ambient cookie to forge with, and the
     * session cookie is only sent same-site anyway.
     */
    static boolean sameOrigin(@Nullable String origin, String host) {
        if (origin == null || origin.isBlank()) {
            return true;
        }
        try {
            URI parsed = URI.create(origin);
            String originHost = parsed.getHost();
            String localHost =
                    host.contains(":") && !host.startsWith("[") ? host.substring(0, host.indexOf(':')) : host;
            if (originHost == null || !originHost.equalsIgnoreCase(localHost)) {
                return false;
            }
            int originPort = parsed.getPort() == -1 ? defaultPort(parsed.getScheme()) : parsed.getPort();
            int localPort = portOf(host);
            return originPort == localPort;
        } catch (IllegalArgumentException malformed) {
            return false;
        }
    }

    private static int portOf(String host) {
        int colon = host.lastIndexOf(':');
        if (colon > -1 && host.indexOf(']') < colon) {
            try {
                return Integer.parseInt(host.substring(colon + 1));
            } catch (NumberFormatException absent) {
                return -1;
            }
        }
        return 80;
    }

    private static int defaultPort(String scheme) {
        return "https".equalsIgnoreCase(scheme) || "wss".equalsIgnoreCase(scheme) ? 443 : 80;
    }

    private static void close(@Nullable WebSocketSession session, CloseStatus status) {
        try {
            if (session != null && session.isOpen()) {
                session.close(status);
            }
        } catch (IOException | RuntimeException ignored) {
            // The peer is already gone; the bridge session is removed either way.
        }
    }
}
