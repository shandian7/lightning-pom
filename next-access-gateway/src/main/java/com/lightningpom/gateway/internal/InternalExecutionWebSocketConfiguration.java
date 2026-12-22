package com.lightningpom.gateway.internal;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/** Registers the internal Docker exec bridge socket beside the public agent socket. */
@Configuration(proxyBeanMethods = false)
public class InternalExecutionWebSocketConfiguration implements WebSocketConfigurer {

    private final DockerExecInternalWebSocketHandler dockerExecs;

    public InternalExecutionWebSocketConfiguration(DockerExecInternalWebSocketHandler dockerExecs) {
        this.dockerExecs = dockerExecs;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(dockerExecs, "/internal/docker-exec").setAllowedOriginPatterns("*");
    }
}
