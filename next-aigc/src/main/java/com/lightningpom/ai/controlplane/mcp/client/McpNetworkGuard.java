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
        URI uri = McpUrlSyntax.parse(rawUrl, maxUrlLength);
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        String host = normalizeHost(uri.getHost());
        if (!schemeAllowed(scheme)) {
            throw McpAddressRules.blocked();
        }
        if (McpUrlSyntax.hasForbiddenComponents(uri) || !McpUrlSyntax.authorityClean(uri.getRawAuthority())) {
            throw McpAddressRules.blocked();
        }
        if (host == null || !McpHostSyntax.valid(host) || uri.getPort() > 65_535) {
            throw McpAddressRules.blocked();
        }
        checkLiteralHost(host);
        if (!McpUrlSyntax.rawCharactersClean(uri.toASCIIString())) {
            throw McpAddressRules.blocked();
        }
        return uri;
    }

    private boolean schemeAllowed(String scheme) {
        if (scheme.equals("https")) {
            return true;
        }
        return scheme.equals("http") && policy.allowPlainHttp();
    }

    private void checkLiteralHost(String host) {
        // Literal IPs can be judged before any DNS/connect. Host names are checked by the guarded
        // resolver against their complete A/AAAA answer; allowedHosts remains exact in both paths.
        if (!McpHostSyntax.literalCandidate(host)) {
            return;
        }
        try {
            InetAddress literal = InetAddress.ofLiteral(host);
            if (literal != null) {
                checkAddresses(host, new InetAddress[] {literal});
            }
        } catch (IllegalArgumentException failure) {
            throw McpAddressRules.blocked();
        }
    }

    /** Resolves every A/AAAA record and applies the same policy to the complete answer set. */
    public InetAddress[] resolveAndCheck(String host) throws UnknownHostException {
        String normalized = normalizeHost(host);
        if (normalized == null || !McpHostSyntax.valid(normalized)) {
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
        if (normalized == null || !McpHostSyntax.valid(normalized) || addresses == null || addresses.length == 0) {
            throw new McpTransportException(McpTransportException.Category.URL_BLOCKED);
        }
        boolean exactHostAllowed = policy.allowsExactHost(normalized);
        for (InetAddress address : addresses) {
            checkAddress(address, exactHostAllowed);
        }
    }

    public void checkAddress(InetAddress address, boolean exactHostAllowed) {
        if (address == null || blockedAddress(address, exactHostAllowed)) {
            throw McpAddressRules.blocked();
        }
    }

    private boolean blockedAddress(InetAddress address, boolean exactHostAllowed) {
        if (McpAddressRules.isCloudMetadata(address) || McpAddressRules.isPermanentlyReserved(address)) {
            return true;
        }
        if (address.isLoopbackAddress()) {
            return !policy.allowLoopback();
        }
        if (McpAddressRules.isLocalPrivate(address)) {
            return !policy.allowPrivateAddresses() && !exactHostAllowed;
        }
        // Any remaining non-global special IPv6 range is denied by default. This conservative
        // branch covers unspecified, multicast, documentation and future special-purpose ranges.
        return address instanceof Inet6Address && !McpAddressRules.looksGlobalUnicastV6(address.getAddress());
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
}
