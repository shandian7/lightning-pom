package com.lightningpom.ai.controlplane.mcp.client;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Objects;
import org.apache.hc.client5.http.DnsResolver;

/**
 * Apache HttpClient resolver that checks the complete DNS answer and then returns the very same
 * address array to the connection operator. Injectable lookups let tests prove that a forbidden
 * record is rejected without standing up a custom DNS server.
 */
public final class GuardedDnsResolver implements DnsResolver {

    @FunctionalInterface
    public interface AddressLookup {
        InetAddress[] lookup(String host) throws UnknownHostException;
    }

    private final McpNetworkGuard guard;
    private final AddressLookup lookup;

    public GuardedDnsResolver(McpNetworkGuard guard) {
        this(guard, InetAddress::getAllByName);
    }

    public GuardedDnsResolver(McpNetworkGuard guard, AddressLookup lookup) {
        this.guard = Objects.requireNonNull(guard);
        this.lookup = Objects.requireNonNull(lookup);
    }

    @Override
    public InetAddress[] resolve(String host) throws UnknownHostException {
        InetAddress[] addresses = lookup.lookup(host);
        // URL_BLOCKED is intentionally unchecked: wrapping it as UnknownHostException would lose
        // the stable SSRF category. Apache propagates this runtime refusal without connecting.
        guard.checkAddresses(host, addresses);
        return addresses.clone();
    }

    @Override
    public String resolveCanonicalHostname(String host) throws UnknownHostException {
        String normalized = McpNetworkGuard.normalizeHost(host);
        if (normalized == null) {
            throw new UnknownHostException("invalid MCP host");
        }
        // Avoid a second, independently cached DNS lookup here. Canonical names are irrelevant to
        // connection routing and to exact allowed-host matching.
        return normalized;
    }
}
