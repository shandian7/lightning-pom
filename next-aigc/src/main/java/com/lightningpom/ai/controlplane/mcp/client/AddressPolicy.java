package com.lightningpom.ai.controlplane.mcp.client;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Exact-host and address-family policy for one remote MCP deployment.
 *
 * <p>An exact allowed host can open that host's private and link-local addresses, but not loopback
 * (which has its own explicit switch), cloud metadata, unspecified, multicast or reserved ranges.
 */
public record AddressPolicy(
        Set<String> allowedHosts, boolean allowPrivateAddresses, boolean allowLoopback, boolean allowPlainHttp) {

    public AddressPolicy {
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        if (allowedHosts != null) {
            for (String host : allowedHosts) {
                normalized.add(McpClientProperties.normalizeConfiguredHost(host));
            }
        }
        allowedHosts = Set.copyOf(normalized);
    }

    public static AddressPolicy strict() {
        return new AddressPolicy(Set.of(), false, false, false);
    }

    public static AddressPolicy from(McpClientProperties properties) {
        return new AddressPolicy(
                Set.copyOf(properties.allowedHosts()),
                properties.allowPrivateAddresses(),
                properties.allowLoopback(),
                properties.allowPlainHttp());
    }

    public boolean allowsExactHost(String normalizedHost) {
        return allowedHosts.contains(normalizedHost);
    }
}
