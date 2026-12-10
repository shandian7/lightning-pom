package com.lightningpom.controlplane.mcp.client;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * The single URL/address policy used by configuration checks, connection tests and the live HTTP
 * transport. The guard itself never performs DNS during URL syntax validation; the Apache resolver
 * calls {@link #checkAddresses(String, InetAddress[])} for every new connection.
 */
public final class McpNetworkGuard {

    private static final int MAX_URL_LENGTH = 1_000;
    private static final List<Cidr4> ALWAYS_BLOCKED_V4 = List.of(
            cidr4("0.0.0.0", 8), // "this network", including 0.0.0.0
            cidr4("192.0.0.0", 24), // IETF protocol assignments
            cidr4("192.0.2.0", 24), // TEST-NET-1
            cidr4("192.88.99.0", 24), // deprecated 6to4 relay anycast
            cidr4("198.18.0.0", 15), // benchmarking
            cidr4("198.51.100.0", 24), // TEST-NET-2
            cidr4("203.0.113.0", 24), // TEST-NET-3
            cidr4("224.0.0.0", 4), // multicast
            cidr4("240.0.0.0", 4)); // reserved + limited broadcast
    private static final List<Cidr4> LOCAL_V4 = List.of(
            cidr4("10.0.0.0", 8),
            cidr4("100.64.0.0", 10), // carrier-grade NAT
            cidr4("169.254.0.0", 16),
            cidr4("172.16.0.0", 12),
            cidr4("192.168.0.0", 16));
    private static final byte[] METADATA_V4_1 = {-87, -2, -87, -2}; // 169.254.169.254
    private static final byte[] METADATA_V4_2 = {-87, -2, -86, 2}; // 169.254.170.2 ECS
    private static final byte[] METADATA_V4_3 = {100, 100, 100, -56}; // 100.100.100.200 Alibaba

    private final AddressPolicy policy;
    private final int maxUrlLength;

    public McpNetworkGuard(AddressPolicy policy) {
        this(policy, MAX_URL_LENGTH);
    }

    public McpNetworkGuard(AddressPolicy policy, int maxUrlLength) {
        this.policy = Objects.requireNonNull(policy);
        this.maxUrlLength = maxUrlLength;
    }

    public static McpNetworkGuard strict() {
        return new McpNetworkGuard(AddressPolicy.strict());
    }

    public AddressPolicy policy() {
        return policy;
    }

    /** Validates and returns the unchanged absolute endpoint URI (apart from outer whitespace). */
    public URI validateUrl(String rawUrl) {
        URI uri = parseUrl(rawUrl);
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("https") && !scheme.equals("http")) {
            throw blocked();
        }
        if (scheme.equals("http") && !policy.allowPlainHttp()) {
            throw blocked();
        }
        if (uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw blocked();
        }
        String rawAuthority = uri.getRawAuthority();
        if (rawAuthority == null || rawAuthority.isBlank() || rawAuthority.indexOf('%') >= 0) {
            throw blocked();
        }
        String host = normalizeHost(uri.getHost());
        if (host == null || host.isEmpty() || !validHostSyntax(host)) {
            throw blocked();
        }
        int port = uri.getPort();
        if (port > 65_535) {
            throw blocked();
        }
        // Literal IPs can be judged before any DNS/connect. Host names are checked by the guarded
        // resolver against their complete A/AAAA answer; allowedHosts remains exact in both paths.
        if (host.matches("[0-9a-f:]+") || host.matches("[0-9.]+")) {
            try {
                InetAddress literal = InetAddress.ofLiteral(host);
                if (literal != null) {
                    checkAddresses(host, new InetAddress[] {literal});
                }
            } catch (IllegalArgumentException failure) {
                throw blocked();
            }
        }
        // Reject encoded control characters and encoded authority separators anywhere in the URL.
        String raw = uri.toASCIIString();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\\' || Character.isISOControl(c) || Character.isWhitespace(c)) {
                throw blocked();
            }
            if (c == '%' && i + 2 < raw.length()) {
                int high = Character.digit(raw.charAt(i + 1), 16);
                int low = Character.digit(raw.charAt(i + 2), 16);
                if (high < 0 || low < 0) {
                    throw blocked();
                }
                int decoded = (high << 4) | low;
                if (decoded < 0x20 || decoded == 0x7f || decoded == '\\') {
                    throw blocked();
                }
                i += 2;
            }
        }
        return uri;
    }

    /** Resolves every A/AAAA record and applies the same policy to the complete answer set. */
    public InetAddress[] resolveAndCheck(String host) throws UnknownHostException {
        String normalized = normalizeHost(host);
        if (normalized == null || !validHostSyntax(normalized)) {
            throw new UnknownHostException("invalid MCP host");
        }
        InetAddress[] addresses = InetAddress.getAllByName(normalized);
        checkAddresses(normalized, addresses);
        return addresses.clone();
    }

    /**
     * Checks all records before Apache is allowed to connect. One forbidden record rejects the
     * whole answer, preventing a fallback race between addresses.
     */
    public void checkAddresses(String host, InetAddress[] addresses) {
        String normalized = normalizeHost(host);
        if (normalized == null || !validHostSyntax(normalized) || addresses == null || addresses.length == 0) {
            throw new McpTransportException(McpTransportException.Category.URL_BLOCKED);
        }
        boolean exactHostAllowed = policy.allowsExactHost(normalized);
        for (InetAddress address : addresses) {
            checkAddress(address, exactHostAllowed);
        }
    }

    public void checkAddress(InetAddress address, boolean exactHostAllowed) {
        if (address == null) {
            throw blocked();
        }
        byte[] bytes = address.getAddress();
        if (isCloudMetadata(address) || isPermanentlyReserved(address)) {
            throw blocked();
        }
        if (address.isLoopbackAddress()) {
            if (!policy.allowLoopback()) {
                throw blocked();
            }
            return;
        }
        if (isLocalPrivate(address)) {
            if (!policy.allowPrivateAddresses() && !exactHostAllowed) {
                throw blocked();
            }
            return;
        }
        // Any remaining non-global special IPv6 range is denied by default. This conservative
        // branch covers unspecified, multicast, documentation and future special-purpose ranges.
        if (address instanceof Inet6Address && !looksGlobalUnicastV6(bytes)) {
            throw blocked();
        }
    }

    public static String normalizeHost(String host) {
        if (host == null) {
            return null;
        }
        String value = host.trim().toLowerCase(Locale.ROOT);
        if (value.startsWith("[") && value.endsWith("]")) {
            value = value.substring(1, value.length() - 1);
        }
        return value;
    }

    /** Exact, case-insensitive host matching. No suffix, wildcard or DNS-name matching is done. */
    public boolean isExactAllowedHost(String host) {
        return policy.allowsExactHost(normalizeHost(host));
    }

    private URI parseUrl(String rawUrl) {
        if (rawUrl == null) {
            throw blocked();
        }
        for (int i = 0; i < rawUrl.length(); i++) {
            if (Character.isISOControl(rawUrl.charAt(i))) {
                throw blocked();
            }
        }
        String value = rawUrl.strip();
        if (value.isEmpty() || value.length() > maxUrlLength) {
            throw blocked();
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\\' || Character.isISOControl(c) || Character.isWhitespace(c)) {
                throw blocked();
            }
        }
        try {
            URI uri = URI.create(value);
            if (!uri.isAbsolute() || uri.isOpaque() || uri.getHost() == null) {
                throw blocked();
            }
            return uri;
        } catch (IllegalArgumentException failure) {
            throw blocked();
        }
    }

    private boolean validHostSyntax(String host) {
        if (host == null || host.isEmpty() || host.length() > 253 || host.indexOf('%') >= 0) {
            return false;
        }
        if (host.indexOf(':') >= 0) {
            // Only actual IPv6 literals are accepted. DNS names containing a colon and IPv6 zone
            // identifiers are rejected rather than interpreted by the resolver.
            if (!host.matches("[0-9a-f:]+")) {
                return false;
            }
            try {
                return InetAddress.ofLiteral(host) instanceof Inet6Address;
            } catch (IllegalArgumentException failure) {
                return false;
            }
        }
        if (!host.matches("[0-9A-Za-z.-]+")) {
            return false;
        }
        if (isNonCanonicalNumericIPv4(host)) {
            return false;
        }
        if (host.matches("[0-9.]+")) {
            // JDK 25's ofLiteral throws for non-literal-looking numeric names. All such names are
            // handled here so legacy short/octal forms are rejected before libc can parse them.
            return host.matches("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}") && validIPv4Octets(host);
        }
        // A numerical-looking legacy form must never reach the libc resolver, which accepts
        // decimal/octal/hex/short forms that URI parsing does not normalize consistently.
        if (host.matches("(?:0[xX][0-9a-fA-F]+|[0-9]+)(?:\\.(?:0[xX][0-9a-fA-F]+|[0-9]+))*")) {
            return false;
        }
        if (host.startsWith(".") || host.endsWith(".") || host.contains("..")) {
            return false;
        }
        for (String label : host.split("\\.", -1)) {
            if (label.isEmpty() || label.length() > 63 || label.startsWith("-") || label.endsWith("-")) {
                return false;
            }
        }
        return true;
    }

    private static boolean isNonCanonicalNumericIPv4(String host) {
        if (!host.matches("[0-9.]+")) {
            return false;
        }
        return !host.matches("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}") || !validIPv4Octets(host);
    }

    private static boolean validIPv4Octets(String host) {
        for (String part : host.split("\\.")) {
            if (part.isEmpty() || part.length() > 3 || Integer.parseInt(part) > 255) {
                return false;
            }
            if (part.length() > 1 && part.charAt(0) == '0') {
                return false; // no octal-looking leading zeroes in a canonical dotted quad
            }
        }
        return true;
    }

    private static boolean isCloudMetadata(InetAddress address) {
        byte[] v4 = mappedIPv4(address);
        if (v4 != null) {
            return Arrays.equals(v4, METADATA_V4_1)
                    || Arrays.equals(v4, METADATA_V4_2)
                    || Arrays.equals(v4, METADATA_V4_3);
        }
        if (address instanceof Inet6Address) {
            byte[] b = address.getAddress();
            // fd00:ec2::254
            byte[] aws = {(byte) 0xfd, 0x00, 0x0e, (byte) 0xc2, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0x02, 0x54};
            if (Arrays.equals(b, aws)) {
                return true;
            }
            // fe80::a9fe:a9fe is link-local metadata on some clouds.
            return b[0] == (byte) 0xfe
                    && b[1] == (byte) 0x80
                    && b[8] == 0
                    && b[9] == 0
                    && b[10] == 0
                    && b[11] == 0
                    && b[12] == (byte) 0xa9
                    && (b[13] & 0xff) == 0xfe
                    && b[14] == (byte) 0xa9
                    && b[15] == (byte) 0xfe;
        }
        return false;
    }

    private static boolean isPermanentlyReserved(InetAddress address) {
        byte[] v4 = mappedIPv4(address);
        if (v4 != null) {
            for (Cidr4 cidr : ALWAYS_BLOCKED_V4) {
                if (cidr.contains(v4)) {
                    return true;
                }
            }
            return false;
        }
        if (!(address instanceof Inet6Address)) {
            return true;
        }
        byte[] b = address.getAddress();
        if (isZero(b)) {
            return true; // :: unspecified (::1 is handled by loopback policy)
        }
        if ((b[0] & 0xff) == 0xff) {
            return true; // ff00::/8 multicast
        }
        if (prefix(b, 0x20, 0x01, 23)) {
            return true; // 2001::/23 IETF protocol assignments (includes Teredo/ORCHID ranges)
        }
        if ((b[0] & 0xff) == 0x20 && (b[1] & 0xff) == 0x01 && (b[2] & 0xff) == 0x0d && (b[3] & 0xff) == 0xb8) {
            return true; // 2001:db8::/32 documentation
        }
        if (prefix(b, 0x01, 0x00, 32)
                && b[4] == 0
                && b[5] == 0
                && b[6] == 0
                && b[7] == 0
                && b[8] == 0
                && b[9] == 0
                && b[10] == 0
                && b[11] == 0) {
            return true; // 100::/64 discard-only
        }
        if (prefix(b, 0x20, 0x02, 16)) {
            return true; // 2002::/16 6to4; embedded IPv4 is not a safe direct route
        }
        return false;
    }

    private static boolean isLocalPrivate(InetAddress address) {
        byte[] v4 = mappedIPv4(address);
        if (v4 != null) {
            for (Cidr4 cidr : LOCAL_V4) {
                if (cidr.contains(v4)) {
                    return true;
                }
            }
            return false;
        }
        if (!(address instanceof Inet6Address)) {
            return false;
        }
        byte[] b = address.getAddress();
        return (b[0] & 0xfe) == 0xfc // fc00::/7 unique local
                || (b[0] & 0xff) == 0xfe && (b[1] & 0xc0) == 0x80 // fe80::/10
                || prefix(b, 0x00, 0x64, 96); // 64:ff9b::/96 NAT64 well-known prefix
    }

    private static boolean looksGlobalUnicastV6(byte[] b) {
        // 2000::/3 is the global unicast allocation. Everything else (including IPv4-compatible
        // ::/96, 6bone and site-local fec0::/10) stays denied even under the private-address switch.
        return (b[0] & 0xe0) == 0x20;
    }

    /** Returns normalized IPv4 bytes for native IPv4, IPv4-mapped and IPv4-compatible addresses. */
    private static byte[] mappedIPv4(InetAddress address) {
        if (address instanceof Inet4Address) {
            return address.getAddress();
        }
        byte[] b = address.getAddress();
        if (b.length != 16) {
            return null;
        }
        boolean mapped = true;
        for (int i = 0; i < 10; i++) {
            mapped &= b[i] == 0;
        }
        mapped &= b[10] == (byte) 0xff && b[11] == (byte) 0xff;
        if (mapped) {
            return Arrays.copyOfRange(b, 12, 16);
        }
        boolean compatible = true;
        for (int i = 0; i < 12; i++) {
            compatible &= b[i] == 0;
        }
        // :: and ::1 are not IPv4-compatible data addresses.
        if (compatible && (b[12] != 0 || b[13] != 0 || b[14] != 0 || b[15] > 1)) {
            return Arrays.copyOfRange(b, 12, 16);
        }
        return null;
    }

    private static boolean isZero(byte[] b) {
        for (byte value : b) {
            if (value != 0) {
                return false;
            }
        }
        return true;
    }

    private static boolean prefix(byte[] address, int first, int second, int bits) {
        if (bits == 16) {
            return (address[0] & 0xff) == first && (address[1] & 0xff) == second;
        }
        if (bits == 23) {
            return (address[0] & 0xff) == first && (address[1] & 0xfe) == (second & 0xfe);
        }
        if (bits == 32) {
            return (address[0] & 0xff) == first
                    && (address[1] & 0xff) == second
                    && (address[2] & 0xff) == 0
                    && (address[3] & 0xff) == 0;
        }
        if (bits == 96) {
            return (address[0] & 0xff) == 0x00
                    && (address[1] & 0xff) == 0x64
                    && (address[2] & 0xff) == 0xff
                    && (address[3] & 0xff) == 0x9b
                    && isZero(Arrays.copyOfRange(address, 4, 12));
        }
        throw new IllegalArgumentException("unsupported prefix");
    }

    private static Cidr4 cidr4(String network, int prefix) {
        try {
            byte[] bytes = InetAddress.getByName(network).getAddress();
            int value = ((bytes[0] & 0xff) << 24)
                    | ((bytes[1] & 0xff) << 16)
                    | ((bytes[2] & 0xff) << 8)
                    | (bytes[3] & 0xff);
            int mask = prefix == 0 ? 0 : -1 << (32 - prefix);
            return new Cidr4(value & mask, mask);
        } catch (UnknownHostException failure) {
            throw new ExceptionInInitializerError(failure);
        }
    }

    private static McpTransportException blocked() {
        return new McpTransportException(McpTransportException.Category.URL_BLOCKED);
    }

    private record Cidr4(int network, int mask) {
        boolean contains(byte[] bytes) {
            int value = ((bytes[0] & 0xff) << 24)
                    | ((bytes[1] & 0xff) << 16)
                    | ((bytes[2] & 0xff) << 8)
                    | (bytes[3] & 0xff);
            return (value & mask) == network;
        }
    }
}
