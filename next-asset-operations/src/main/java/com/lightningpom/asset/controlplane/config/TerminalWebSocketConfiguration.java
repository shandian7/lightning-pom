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
package com.lightningpom.asset.controlplane.config;

import com.lightningpom.asset.controlplane.terminal.TerminalHandshakeInterceptor;
import com.lightningpom.asset.controlplane.terminal.TerminalWebSocketHandler;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * Registers the operator terminal socket next to the agent session. {@code setAllowedOriginPatterns("*")}
 * is only the transport-level default; {@link TerminalHandshakeInterceptor} is what enforces same-origin,
 * because the origin header is the one thing a browser cannot lie about on a handshake it initiates.
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSocket
public class TerminalWebSocketConfiguration implements WebSocketConfigurer {

    private final TerminalWebSocketHandler handler;

    public TerminalWebSocketConfiguration(TerminalWebSocketHandler handler) {
        this.handler = handler;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(handler, "/api/v1/assets/*/terminal")
                .addInterceptors(new TerminalHandshakeInterceptor())
                .setAllowedOriginPatterns("*");
    }
}
