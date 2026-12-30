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

import com.lightningpom.core.security.Principal;
import com.lightningpom.platform.controlplane.logging.LogLabels;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

/**
 * The gate in front of the terminal socket: same origin, an authenticated operator, and an asset id in the
 * path. The ticket is not checked here because it is consumed by the handler; this gate is what makes the
 * session on the other side the one that was already signed in.
 *
 * <p>A missing {@code Origin} is allowed: non-browser clients have no ambient cookie to forge with. When it is
 * present, its host and port have to match the request's own; that is the cross-site WebSocket-hijacking
 * defence, because the cookie is sent on the handshake and the ticket alone would not prove who asked.
 */
public final class TerminalHandshakeInterceptor implements HandshakeInterceptor {

    static final String PRINCIPAL_ATTRIBUTE = "terminal-principal";
    static final String ASSET_ATTRIBUTE = "terminal-asset";
    /** Bounded, sanitized client identity for the terminal.open audit row (P2#15). */
    static final String CLIENT_IP_ATTRIBUTE = "terminal-client-ip";

    static final String USER_AGENT_ATTRIBUTE = "terminal-user-agent";

    @Override
    public boolean beforeHandshake(
            ServerHttpRequest request,
            ServerHttpResponse response,
            WebSocketHandler handler,
            Map<String, Object> attributes) {
        if (!originAllowed(request)) {
            response.setStatusCode(HttpStatus.FORBIDDEN);
            return false;
        }
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication != null && authentication.getPrincipal() instanceof Principal caller)) {
            response.setStatusCode(HttpStatus.UNAUTHORIZED);
            return false;
        }
        UUID asset = parseAssetId(request);
        if (asset == null) {
            response.setStatusCode(HttpStatus.NOT_FOUND);
            return false;
        }
        attributes.put(ASSET_ATTRIBUTE, asset);
        attributes.put(PRINCIPAL_ATTRIBUTE, caller);
        captureClientAttributes(request, attributes);
        return true;
    }

    /** A missing Origin is allowed; a present one has to match the request's own host and port. */
    private static boolean originAllowed(ServerHttpRequest request) {
        String origin = request.getHeaders().getOrigin();
        return origin == null || sameOrigin(origin, request.getURI());
    }

    /**
     * The asset id sits at {@code /api/v1/assets/<id>/terminal}; anything else, or an id that is not a UUID,
     * is a 404. Both shapes answer the same status, so one null stands for both.
     */
    private static UUID parseAssetId(ServerHttpRequest request) {
        String[] segments = request.getURI().getPath().split("/");
        if (segments.length != 6
                || !"api".equals(segments[1])
                || !"v1".equals(segments[2])
                || !"assets".equals(segments[3])
                || !"terminal".equals(segments[5])) {
            return null;
        }
        try {
            return UUID.fromString(segments[4]);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * Captured on the handshake, where the peer is still known; the WS handler records them on the
     * terminal.open audit row. getRemoteAddress is the socket peer, never a client-controlled header.
     */
    private static void captureClientAttributes(ServerHttpRequest request, Map<String, Object> attributes) {
        InetSocketAddress peer = request.getRemoteAddress();
        if (peer != null && peer.getAddress() != null) {
            attributes.put(CLIENT_IP_ATTRIBUTE, LogLabels.safe(peer.getAddress().getHostAddress()));
        }
        String userAgent = request.getHeaders().getFirst("User-Agent");
        if (userAgent != null && !userAgent.isBlank()) {
            attributes.put(USER_AGENT_ATTRIBUTE, LogLabels.safe(userAgent));
        }
    }

    @Override
    public void afterHandshake(
            ServerHttpRequest request, ServerHttpResponse response, WebSocketHandler handler, Exception exception) {}

    private static boolean sameOrigin(String origin, URI requestUri) {
        URI parsed;
        try {
            parsed = URI.create(origin);
        } catch (IllegalArgumentException e) {
            return false;
        }
        String originHost = parsed.getHost();
        String requestHost = requestUri.getHost();
        if (originHost == null || requestHost == null || !originHost.equalsIgnoreCase(requestHost)) {
            return false;
        }
        int originPort = parsed.getPort() == -1 ? defaultPort(parsed.getScheme()) : parsed.getPort();
        int requestPort = requestUri.getPort() == -1 ? defaultPort(requestUri.getScheme()) : requestUri.getPort();
        return originPort == requestPort;
    }

    private static int defaultPort(String scheme) {
        return "https".equalsIgnoreCase(scheme) || "wss".equalsIgnoreCase(scheme) ? 443 : 80;
    }
}
