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
