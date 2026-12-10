package com.lightningpom.controlplane.mcp.client;

import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Deployment-wide bounds for remote MCP connections. Tenant/server configuration may tighten a
 * timeout, but can never raise these limits.
 *
 * <p>The properties record is intentionally independent of the WP1 server entity. Configuration
 * can be enabled later with {@code @EnableConfigurationProperties(McpClientProperties.class)}; no
 * application class is modified by the transport slice.
 */
@ConfigurationProperties(prefix = "lightningpom.mcp.client")
public record McpClientProperties(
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

    public static final int DEFAULT_MAX_RESPONSE_BYTES = 2 * 1024 * 1024;
    public static final int DEFAULT_MAX_TOOLS_PER_SERVER = 200;

    public McpClientProperties {
        requireDuration("connect-timeout", connectTimeout, Duration.ofMillis(1), Duration.ofMinutes(2));
        requireDuration("initialize-timeout", initializeTimeout, Duration.ofMillis(1), Duration.ofMinutes(10));
        requireDuration("request-timeout", requestTimeout, Duration.ofMillis(1), Duration.ofMinutes(10));
        requireDuration("shutdown-timeout", shutdownTimeout, Duration.ofMillis(1), Duration.ofMinutes(1));
        requireDuration("idle-ttl", idleTtl, Duration.ofSeconds(1), Duration.ofHours(24));
        requireDuration("cancellation-timeout", cancellationTimeout, Duration.ofMillis(1), Duration.ofSeconds(10));

        maxCachedServersPerTenant = range("max-cached-servers-per-tenant", maxCachedServersPerTenant, 1, 1_000);
        maxResponseBytes = range("max-response-bytes", maxResponseBytes, 1_024, 64 * 1024 * 1024);
        // 200 is a protocol/catalogue ceiling in P0, not merely a default that an operator can raise.
        maxToolsPerServer = range("max-tools-per-server", maxToolsPerServer, 1, 200);
        maxApprovedToolsPerChat = range("max-approved-tools-per-chat", maxApprovedToolsPerChat, 1, 200);
        maxToolDefinitionBytes = range("max-tool-definition-bytes", maxToolDefinitionBytes, 256, 1024 * 1024);
        maxToolArgumentsBytes = range("max-tool-arguments-bytes", maxToolArgumentsBytes, 256, 65_536);
        maxToolResultChars = range("max-tool-result-chars", maxToolResultChars, 256, 200_000);
        maxToolOutputExcerptChars = range("max-tool-output-excerpt-chars", maxToolOutputExcerptChars, 64, 20_000);
        if (maxToolOutputExcerptChars > maxToolResultChars) {
            throw new IllegalArgumentException("max-tool-output-excerpt-chars cannot exceed max-tool-result-chars");
        }
        maxModelRounds = range("max-model-rounds", maxModelRounds, 1, 32);
        maxToolCallsTotal = range("max-tool-calls-total", maxToolCallsTotal, 1, 200);
        maxToolCallsPerRound = range("max-tool-calls-per-round", maxToolCallsPerRound, 1, 32);
        if (maxToolCallsPerRound > maxToolCallsTotal) {
            throw new IllegalArgumentException("max-tool-calls-per-round cannot exceed max-tool-calls-total");
        }
        maxUrlLength = range("max-url-length", maxUrlLength, 100, 4_000);
        maxHeaders = range("max-headers", maxHeaders, 0, 20);
        maxHeaderJsonBytes = range("max-header-json-bytes", maxHeaderJsonBytes, 0, 16_384);
        maxSseLineBytes = range("max-sse-line-bytes", maxSseLineBytes, 1_024, maxResponseBytes);
        maxSseEvents = range("max-sse-events", maxSseEvents, 1, 100_000);
        maxSseLines = range("max-sse-lines", maxSseLines, 1, 1_000_000);

        if (allowedHosts == null) {
            allowedHosts = List.of();
        }
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        for (String host : allowedHosts) {
            normalized.add(normalizeConfiguredHost(host));
        }
        allowedHosts = List.copyOf(normalized);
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
            return requestTimeout;
        }
        return requested.compareTo(requestTimeout) < 0 ? requested : requestTimeout;
    }

    static String normalizeConfiguredHost(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("allowed-hosts entries must not be blank");
        }
        String host = value.trim();
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        if (host.isEmpty() || host.length() > 253 || host.indexOf('*') >= 0 || host.indexOf('.') == 0) {
            throw new IllegalArgumentException("allowed-hosts accepts exact host names only");
        }
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if (c <= 0x20 || c == 0x7f || c == '/' || c == '\\' || c == '@' || c == '?' || c == '#') {
                throw new IllegalArgumentException("allowed-hosts contains an invalid host");
            }
        }
        // A colon is valid only in an IPv6 literal. The network guard parses it without doing DNS.
        if (host.indexOf(':') >= 0) {
            try {
                if (java.net.InetAddress.getByName(host).getHostAddress().indexOf(':') < 0) {
                    throw new IllegalArgumentException("allowed-hosts IPv6 literal is invalid");
                }
            } catch (java.net.UnknownHostException failure) {
                throw new IllegalArgumentException("allowed-hosts contains an invalid IP literal");
            }
        }
        return host.toLowerCase(Locale.ROOT);
    }

    private static void requireDuration(String name, Duration value, Duration minimum, Duration maximum) {
        if (value == null || value.compareTo(minimum) < 0 || value.compareTo(maximum) > 0) {
            throw new IllegalArgumentException(name + " must be between " + minimum + " and " + maximum);
        }
    }

    private static int range(String name, int value, int minimum, int maximum) {
        if (value < minimum || value > maximum) {
            throw new IllegalArgumentException(name + " must be between " + minimum + " and " + maximum);
        }
        return value;
    }
}
