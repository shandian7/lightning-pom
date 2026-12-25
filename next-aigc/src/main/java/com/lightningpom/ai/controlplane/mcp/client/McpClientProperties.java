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
package com.lightningpom.ai.controlplane.mcp.client;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Deployment-wide bounds for remote MCP connections. Tenant/server configuration may tighten a
 * timeout, but can never raise these limits.
 *
 * <p>The properties object is intentionally independent of the WP1 server entity. Configuration
 * can be enabled later with {@code @EnableConfigurationProperties(McpClientProperties.class)}; no
 * application class is modified by the transport slice.
 *
 * <p>The former 28 flat record components are grouped into connection, tool/chat/SSE limits and network
 * policy internally, while the single public constructor and the flat accessors keep the Spring Boot
 * property keys and the callers unchanged. It is a value object class rather than a record because Spring
 * Boot's flat property binding cannot bind through nested record components without changing the keys.
 */
@ConfigurationProperties(prefix = "lightningpom.mcp.client")
@SuppressWarnings("PMD.ExcessiveParameterList")
public final class McpClientProperties {

    public static final int DEFAULT_MAX_RESPONSE_BYTES = 2 * 1024 * 1024;
    public static final int DEFAULT_MAX_TOOLS_PER_SERVER = 200;

    private final McpConnection connection;
    private final McpToolLimits toolLimits;
    private final McpChatLimits chatLimits;
    private final McpSseLimits sseLimits;
    private final McpNetworkPolicy networkPolicy;

    public McpClientProperties(
            boolean enabled,
            Duration connectTimeout,
            Duration initializeTimeout,
            Duration requestTimeout,
            Duration shutdownTimeout,
            Duration idleTtl,
            Duration cancellationTimeout,
            int maxCachedServersPerTenant,
            int maxResponseBytes,
            int maxToolsPerServer,
            int maxApprovedToolsPerChat,
            int maxToolDefinitionBytes,
            int maxToolArgumentsBytes,
            int maxToolResultChars,
            int maxToolOutputExcerptChars,
            int maxModelRounds,
            int maxToolCallsTotal,
            int maxToolCallsPerRound,
            int maxUrlLength,
            int maxHeaders,
            int maxHeaderJsonBytes,
            int maxSseLineBytes,
            int maxSseEvents,
            int maxSseLines,
            List<String> allowedHosts,
            boolean allowPrivateAddresses,
            boolean allowLoopback,
            boolean allowPlainHttp) {
        this.connection = McpClientPropertiesValidation.connection(
                enabled,
                connectTimeout,
                initializeTimeout,
                requestTimeout,
                shutdownTimeout,
                idleTtl,
                cancellationTimeout);
        this.toolLimits = McpClientPropertiesValidation.toolLimits(
                maxCachedServersPerTenant,
                maxResponseBytes,
                maxToolsPerServer,
                maxApprovedToolsPerChat,
                maxToolDefinitionBytes,
                maxToolArgumentsBytes,
                maxToolResultChars,
                maxToolOutputExcerptChars);
        this.chatLimits = McpClientPropertiesValidation.chatLimits(
                maxModelRounds, maxToolCallsTotal, maxToolCallsPerRound, maxUrlLength, maxHeaders, maxHeaderJsonBytes);
        this.sseLimits =
                McpClientPropertiesValidation.sseLimits(maxSseLineBytes, maxSseEvents, maxSseLines, maxResponseBytes);
        this.networkPolicy = new McpNetworkPolicy(
                McpClientPropertiesValidation.hosts(allowedHosts),
                allowPrivateAddresses,
                allowLoopback,
                allowPlainHttp);
    }

    /** The exact deployment defaults from the MCP implementation plan. */
    public static McpClientProperties defaults() {
        return new McpClientProperties(
                true,
                Duration.ofSeconds(10),
                Duration.ofSeconds(15),
                Duration.ofSeconds(30),
                Duration.ofSeconds(5),
                Duration.ofMinutes(10),
                Duration.ofSeconds(2),
                20,
                DEFAULT_MAX_RESPONSE_BYTES,
                DEFAULT_MAX_TOOLS_PER_SERVER,
                50,
                65_536,
                16_384,
                32_000,
                2_000,
                8,
                24,
                8,
                1_000,
                20,
                16_384,
                65_536,
                10_000,
                100_000,
                List.of(),
                false,
                false,
                false);
    }

    /** A per-server request timeout may only tighten the deployment-wide request timeout. */
    public Duration capRequestTimeout(Duration requested) {
        if (requested == null || requested.isZero() || requested.isNegative()) {
            return connection.requestTimeout();
        }
        return requested.compareTo(connection.requestTimeout()) < 0 ? requested : connection.requestTimeout();
    }

    static String normalizeConfiguredHost(String value) {
        return McpClientPropertiesValidation.normalizeConfiguredHost(value);
    }

    public boolean enabled() {
        return connection.enabled();
    }

    public Duration connectTimeout() {
        return connection.connectTimeout();
    }

    public Duration initializeTimeout() {
        return connection.initializeTimeout();
    }

    public Duration requestTimeout() {
        return connection.requestTimeout();
    }

    public Duration shutdownTimeout() {
        return connection.shutdownTimeout();
    }

    public Duration idleTtl() {
        return connection.idleTtl();
    }

    public Duration cancellationTimeout() {
        return connection.cancellationTimeout();
    }

    public int maxCachedServersPerTenant() {
        return toolLimits.maxCachedServersPerTenant();
    }

    public int maxResponseBytes() {
        return toolLimits.maxResponseBytes();
    }

    public int maxToolsPerServer() {
        return toolLimits.maxToolsPerServer();
    }

    public int maxApprovedToolsPerChat() {
        return toolLimits.maxApprovedToolsPerChat();
    }

    public int maxToolDefinitionBytes() {
        return toolLimits.maxToolDefinitionBytes();
    }

    public int maxToolArgumentsBytes() {
        return toolLimits.maxToolArgumentsBytes();
    }

    public int maxToolResultChars() {
        return toolLimits.maxToolResultChars();
    }

    public int maxToolOutputExcerptChars() {
        return toolLimits.maxToolOutputExcerptChars();
    }

    public int maxModelRounds() {
        return chatLimits.maxModelRounds();
    }

    public int maxToolCallsTotal() {
        return chatLimits.maxToolCallsTotal();
    }

    public int maxToolCallsPerRound() {
        return chatLimits.maxToolCallsPerRound();
    }

    public int maxUrlLength() {
        return chatLimits.maxUrlLength();
    }

    public int maxHeaders() {
        return chatLimits.maxHeaders();
    }

    public int maxHeaderJsonBytes() {
        return chatLimits.maxHeaderJsonBytes();
    }

    public int maxSseLineBytes() {
        return sseLimits.maxSseLineBytes();
    }

    public int maxSseEvents() {
        return sseLimits.maxSseEvents();
    }

    public int maxSseLines() {
        return sseLimits.maxSseLines();
    }

    public List<String> allowedHosts() {
        return networkPolicy.allowedHosts();
    }

    public boolean allowPrivateAddresses() {
        return networkPolicy.allowPrivateAddresses();
    }

    public boolean allowLoopback() {
        return networkPolicy.allowLoopback();
    }

    public boolean allowPlainHttp() {
        return networkPolicy.allowPlainHttp();
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof McpClientProperties that)) {
            return false;
        }
        return Objects.equals(connection, that.connection)
                && Objects.equals(toolLimits, that.toolLimits)
                && Objects.equals(chatLimits, that.chatLimits)
                && Objects.equals(sseLimits, that.sseLimits)
                && Objects.equals(networkPolicy, that.networkPolicy);
    }

    @Override
    public int hashCode() {
        return Objects.hash(connection, toolLimits, chatLimits, sseLimits, networkPolicy);
    }

    @Override
    public String toString() {
        return "McpClientProperties[enabled=" + connection.enabled() + ", maxResponseBytes="
                + toolLimits.maxResponseBytes() + ", maxToolsPerServer=" + toolLimits.maxToolsPerServer()
                + ", allowedHosts=" + networkPolicy.allowedHosts() + "]";
    }

    record McpConnection(
            boolean enabled,
            Duration connectTimeout,
            Duration initializeTimeout,
            Duration requestTimeout,
            Duration shutdownTimeout,
            Duration idleTtl,
            Duration cancellationTimeout) {}

    record McpToolLimits(
            int maxCachedServersPerTenant,
            int maxResponseBytes,
            int maxToolsPerServer,
            int maxApprovedToolsPerChat,
            int maxToolDefinitionBytes,
            int maxToolArgumentsBytes,
            int maxToolResultChars,
            int maxToolOutputExcerptChars) {}

    record McpChatLimits(
            int maxModelRounds,
            int maxToolCallsTotal,
            int maxToolCallsPerRound,
            int maxUrlLength,
            int maxHeaders,
            int maxHeaderJsonBytes) {}

    record McpSseLimits(int maxSseLineBytes, int maxSseEvents, int maxSseLines) {}

    record McpNetworkPolicy(
            List<String> allowedHosts, boolean allowPrivateAddresses, boolean allowLoopback, boolean allowPlainHttp) {}
}
