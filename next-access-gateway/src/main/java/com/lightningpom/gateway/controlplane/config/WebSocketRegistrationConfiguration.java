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

import com.lightningpom.gateway.controlplane.session.AgentSessionHandler;
import com.lightningpom.session.FrameCodec;
import com.lightningpom.session.SessionPaths;
import jakarta.servlet.ServletContext;
import jakarta.websocket.server.ServerContainer;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * Kept apart from the bean wiring on purpose: a {@code WebSocketConfigurer} that also declares the
 * handler as one of its own {@code @Bean} methods cannot constructor-inject that handler without a
 * circular creation, and {@code proxyBeanMethods = false} rules out calling the method instead.
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSocket
public class WebSocketRegistrationConfiguration implements WebSocketConfigurer {

    private final AgentSessionHandler agentSessions;

    public WebSocketRegistrationConfiguration(AgentSessionHandler agentSessions) {
        this.agentSessions = agentSessions;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(agentSessions, SessionPaths.AGENT_SESSION).setAllowedOriginPatterns("*");
    }

    /**
     * The servlet container's own inbound limit, raised to the frame cap the codec already enforces.
     *
     * <p>Tomcat defaults a WebSocket session's inbound text buffer to 8 KiB, and a legal frame can be bigger
     * than that: {@code FILE_OPEN_ACK} carries every block index the receiver still needs, so it grows with
     * the file size divided by {@code lightningpom.transfer.chunk-bytes}. Measured at the two chunk sizes this
     * deployment actually runs — an eight-megabyte new file is a 253-character acknowledgement at the default
     * 128 KiB chunks and a 9 201-character one at 4 KiB chunks, so the ceiling is crossed at roughly 326 MB
     * of file per 8 KiB of buffer. The frame cap of 262 144 characters is itself run out at 45 517 blocks,
     * and the protocol refuses at 45 000 — about 5.5 GiB of file at the default 128 KiB chunks, and only
     * about 176 MiB at the 4 KiB chunks this project's own contract suite runs at — so it is a ceiling on the
     * geometry, not a distance nobody travels, and it is refused where it can still be refused cheaply (see
     * {@code FileOpenAck.MAX_MISSING_BLOCKS}) rather than discovered here. What the container does with
     * an inbound message that overflows its buffer is <em>close the session</em>, which is why the wide
     * geometry has to be answered before it is tried: the operator gets "the agent did not answer" and the
     * agent sees a reconnect, neither of which names a size.
     *
     * <p>The invariant being restored: the only frame limit that should ever fire is {@code next-protocol}'s,
     * and this is where the container is told to stop competing with it.
     *
     * <p>{@code ServletServerContainerFactoryBean} is Spring's own way to say this, and it was tried first:
     * its {@code afterPropertiesSet} <em>asserts</em> that the container is already published as a servlet
     * context attribute, so declaring it broke every MockMvc slice in this module — a mock servlet context has
     * no container, and a setting that only means something to a running one took the whole application
     * context down with it. Looking the container up and leaving it alone when it is not there is the same
     * instruction with the same reach: it fires once, during the refresh that precedes the first handshake,
     * and Tomcat copies the default into every session created after. The reach is asserted rather than
     * assumed — with these two calls removed, the contract suite's oversized-acknowledgement push fails with
     * "the session ended during transfer".
     */
    @Bean
    InitializingBean agentWebSocketInboundLimits(ServletContext servletContext) {
        return () -> {
            if (servletContext.getAttribute(ServerContainer.class.getName()) instanceof ServerContainer container) {
                container.setDefaultMaxTextMessageBufferSize(FrameCodec.MAX_FRAME_CHARS);
                container.setDefaultMaxBinaryMessageBufferSize(FrameCodec.MAX_FRAME_CHARS);
            }
        };
    }
}
