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

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.Objects;

/**
 * The single URL/address policy used by configuration checks, connection tests and the live HTTP
 * transport. The guard itself never performs DNS during URL syntax validation; the Apache resolver
 * calls {@link #checkAddresses(String, InetAddress[])} for every new connection.
 */
public final class McpNetworkGuard {

    private static final int MAX_URL_LENGTH = 1_000;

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
            throw McpAddressRules.blocked();
        }
        if (scheme.equals("http") && !policy.allowPlainHttp()) {
            throw McpAddressRules.blocked();
        }
        if (uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw McpAddressRules.blocked();
        }
        String rawAuthority = uri.getRawAuthority();
        if (rawAuthority == null || rawAuthority.isBlank() || rawAuthority.indexOf('%') >= 0) {
            throw McpAddressRules.blocked();
        }
        String host = normalizeHost(uri.getHost());
        if (host == null || host.isEmpty() || !validHostSyntax(host)) {
            throw McpAddressRules.blocked();
        }
        int port = uri.getPort();
        if (port > 65_535) {
            throw McpAddressRules.blocked();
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
                throw McpAddressRules.blocked();
            }
        }
        // Reject encoded control characters and encoded authority separators anywhere in the URL.
        String raw = uri.toASCIIString();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '\\' || Character.isISOControl(c) || Character.isWhitespace(c)) {
                throw McpAddressRules.blocked();
            }
            if (c == '%' && i + 2 < raw.length()) {
                int high = Character.digit(raw.charAt(i + 1), 16);
                int low = Character.digit(raw.charAt(i + 2), 16);
                if (high < 0 || low < 0) {
                    throw McpAddressRules.blocked();
                }
                int decoded = (high << 4) | low;
                if (decoded < 0x20 || decoded == 0x7f || decoded == '\\') {
                    throw McpAddressRules.blocked();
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
            throw McpAddressRules.blocked();
        }
        byte[] bytes = address.getAddress();
        if (McpAddressRules.isCloudMetadata(address) || McpAddressRules.isPermanentlyReserved(address)) {
            throw McpAddressRules.blocked();
        }
        if (address.isLoopbackAddress()) {
            if (!policy.allowLoopback()) {
                throw McpAddressRules.blocked();
            }
            return;
        }
        if (McpAddressRules.isLocalPrivate(address)) {
            if (!policy.allowPrivateAddresses() && !exactHostAllowed) {
                throw McpAddressRules.blocked();
            }
            return;
        }
        // Any remaining non-global special IPv6 range is denied by default. This conservative
        // branch covers unspecified, multicast, documentation and future special-purpose ranges.
        if (address instanceof Inet6Address && !McpAddressRules.looksGlobalUnicastV6(bytes)) {
            throw McpAddressRules.blocked();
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
            throw McpAddressRules.blocked();
        }
        for (int i = 0; i < rawUrl.length(); i++) {
            if (Character.isISOControl(rawUrl.charAt(i))) {
                throw McpAddressRules.blocked();
            }
        }
        String value = rawUrl.strip();
        if (value.isEmpty() || value.length() > maxUrlLength) {
            throw McpAddressRules.blocked();
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\\' || Character.isISOControl(c) || Character.isWhitespace(c)) {
                throw McpAddressRules.blocked();
            }
        }
        try {
            URI uri = URI.create(value);
            if (!uri.isAbsolute() || uri.isOpaque() || uri.getHost() == null) {
                throw McpAddressRules.blocked();
            }
            return uri;
        } catch (IllegalArgumentException failure) {
            throw McpAddressRules.blocked();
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
        if (McpAddressRules.isNonCanonicalNumericIPv4(host)) {
            return false;
        }
        if (host.matches("[0-9.]+")) {
            // JDK 25's ofLiteral throws for non-literal-looking numeric names. All such names are
            // handled here so legacy short/octal forms are rejected before libc can parse them.
            return host.matches("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}") && McpAddressRules.validIPv4Octets(host);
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
}
