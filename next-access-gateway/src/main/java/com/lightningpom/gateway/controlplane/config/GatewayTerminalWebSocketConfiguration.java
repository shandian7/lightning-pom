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
package com.lightningpom.gateway.controlplane.config;

import com.lightningpom.gateway.controlplane.session.GatewayTerminalBridge;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.client.WebSocketClient;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;

/**
 * The terminal socket at the edge, bridging to the asset service that owns the SSH session.
 *
 * <p>Same path as the asset service's own handler, so the console's URL needs no branch for the split. The
 * transport-level {@code allowedOriginPatterns("*")} is only the container default; the same-origin check lives in
 * {@link GatewayTerminalBridge}, because the origin header is what a browser cannot lie about on a handshake it
 * initiates.
 */
@Configuration(proxyBeanMethods = false)
public class GatewayTerminalWebSocketConfiguration {

    /**
     * The client half of the bridge. Declared here rather than in the bridge so the bridge stays a plain handler
     * with one dependency, and so the container-backed client has an owner the context can close.
     */
    @Bean
    WebSocketClient terminalWebSocketClient() {
        return new StandardWebSocketClient();
    }

    /** Registered through a bean method so the handler is resolved after this configuration, not during it. */
    @Bean
    WebSocketConfigurer terminalWebSocket(GatewayTerminalBridge bridge) {
        return registry ->
                registry.addHandler(bridge, "/api/v1/assets/*/terminal").setAllowedOriginPatterns("*");
    }
}
