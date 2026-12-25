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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/** Validation and normalization helpers for {@link McpClientProperties}; extracted to keep its file concise. */
final class McpClientPropertiesValidation {

    private McpClientPropertiesValidation() {}

    static McpClientProperties.McpConnection connection(
            boolean enabled,
            Duration connectTimeout,
            Duration initializeTimeout,
            Duration requestTimeout,
            Duration shutdownTimeout,
            Duration idleTtl,
            Duration cancellationTimeout) {
        requireDuration("connect-timeout", connectTimeout, Duration.ofMillis(1), Duration.ofMinutes(2));
        requireDuration("initialize-timeout", initializeTimeout, Duration.ofMillis(1), Duration.ofMinutes(10));
        requireDuration("request-timeout", requestTimeout, Duration.ofMillis(1), Duration.ofMinutes(10));
        requireDuration("shutdown-timeout", shutdownTimeout, Duration.ofMillis(1), Duration.ofMinutes(1));
        requireDuration("idle-ttl", idleTtl, Duration.ofSeconds(1), Duration.ofHours(24));
        requireDuration("cancellation-timeout", cancellationTimeout, Duration.ofMillis(1), Duration.ofSeconds(10));
        return new McpClientProperties.McpConnection(
                enabled,
                connectTimeout,
                initializeTimeout,
                requestTimeout,
                shutdownTimeout,
                idleTtl,
                cancellationTimeout);
    }

    static McpClientProperties.McpToolLimits toolLimits(
            int maxCachedServersPerTenant,
            int maxResponseBytes,
            int maxToolsPerServer,
            int maxApprovedToolsPerChat,
            int maxToolDefinitionBytes,
            int maxToolArgumentsBytes,
            int maxToolResultChars,
            int maxToolOutputExcerptChars) {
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
        return new McpClientProperties.McpToolLimits(
                maxCachedServersPerTenant,
                maxResponseBytes,
                maxToolsPerServer,
                maxApprovedToolsPerChat,
                maxToolDefinitionBytes,
                maxToolArgumentsBytes,
                maxToolResultChars,
                maxToolOutputExcerptChars);
    }

    static McpClientProperties.McpChatLimits chatLimits(
            int maxModelRounds,
            int maxToolCallsTotal,
            int maxToolCallsPerRound,
            int maxUrlLength,
            int maxHeaders,
            int maxHeaderJsonBytes) {
        maxModelRounds = range("max-model-rounds", maxModelRounds, 1, 32);
        maxToolCallsTotal = range("max-tool-calls-total", maxToolCallsTotal, 1, 200);
        maxToolCallsPerRound = range("max-tool-calls-per-round", maxToolCallsPerRound, 1, 32);
        if (maxToolCallsPerRound > maxToolCallsTotal) {
            throw new IllegalArgumentException("max-tool-calls-per-round cannot exceed max-tool-calls-total");
        }
        maxUrlLength = range("max-url-length", maxUrlLength, 100, 4_000);
        maxHeaders = range("max-headers", maxHeaders, 0, 20);
        maxHeaderJsonBytes = range("max-header-json-bytes", maxHeaderJsonBytes, 0, 16_384);
        return new McpClientProperties.McpChatLimits(
                maxModelRounds, maxToolCallsTotal, maxToolCallsPerRound, maxUrlLength, maxHeaders, maxHeaderJsonBytes);
    }

    static McpClientProperties.McpSseLimits sseLimits(
            int maxSseLineBytes, int maxSseEvents, int maxSseLines, int maxResponseBytes) {
        maxSseLineBytes = range("max-sse-line-bytes", maxSseLineBytes, 1_024, maxResponseBytes);
        maxSseEvents = range("max-sse-events", maxSseEvents, 1, 100_000);
        maxSseLines = range("max-sse-lines", maxSseLines, 1, 1_000_000);
        return new McpClientProperties.McpSseLimits(maxSseLineBytes, maxSseEvents, maxSseLines);
    }

    static List<String> hosts(List<String> allowedHosts) {
        if (allowedHosts == null) {
            return List.of();
        }
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        for (String host : allowedHosts) {
            normalized.add(normalizeConfiguredHost(host));
        }
        return List.copyOf(normalized);
    }

    static String normalizeConfiguredHost(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("allowed-hosts entries must not be blank");
        }
        String host = stripBrackets(value.trim());
        requireValidHost(host);
        requireValidIpv6(host);
        return host.toLowerCase(Locale.ROOT);
    }

    private static String stripBrackets(String host) {
        if (host.startsWith("[") && host.endsWith("]")) {
            return host.substring(1, host.length() - 1);
        }
        return host;
    }

    private static void requireValidHost(String host) {
        if (host.isEmpty() || host.length() > 253 || host.indexOf('*') >= 0 || host.indexOf('.') == 0) {
            throw new IllegalArgumentException("allowed-hosts accepts exact host names only");
        }
        requireSafeCharacters(host);
    }

    private static void requireSafeCharacters(String host) {
        for (int i = 0; i < host.length(); i++) {
            if (invalidHostCharacter(host.charAt(i))) {
                throw new IllegalArgumentException("allowed-hosts contains an invalid host");
            }
        }
    }

    private static boolean invalidHostCharacter(char c) {
        return c <= 0x20 || c == 0x7f || c == '/' || c == '\\' || c == '@' || c == '?' || c == '#';
    }

    /** A colon is valid only in an IPv6 literal. The network guard parses it without doing DNS. */
    private static void requireValidIpv6(String host) {
        if (host.indexOf(':') < 0) {
            return;
        }
        try {
            if (java.net.InetAddress.getByName(host).getHostAddress().indexOf(':') < 0) {
                throw new IllegalArgumentException("allowed-hosts IPv6 literal is invalid");
            }
        } catch (java.net.UnknownHostException failure) {
            throw new IllegalArgumentException("allowed-hosts contains an invalid IP literal");
        }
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
