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
package com.lightningpom.observability.controlplane.alert;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * What an outbound webhook may reach. The defaults refuse plain HTTP and every non-public address; a deployment
 * that runs its own receiver inside the network has to say so by listing the host or widening the private
 * allowance, never by a tenant-editable field.
 *
 * <p>Every resolved address is checked, and one refused address refuses the whole host: a name that answers with
 * both a public and a private address is exactly the DNS-rebinding shape this policy exists to stop.
 */
public record AlertOutboundPolicy(boolean allowHttp, boolean allowPrivate, Set<String> allowedHosts)
        implements OutboundDestinationPolicy {

    public AlertOutboundPolicy {
        allowedHosts = allowedHosts == null
                ? Set.of()
                : allowedHosts.stream()
                        .map(host -> host.toLowerCase(Locale.ROOT))
                        .collect(Collectors.toUnmodifiableSet());
    }

    public static AlertOutboundPolicy strict() {
        return new AlertOutboundPolicy(false, false, Set.of());
    }

    /** @return the first validated address; the transport connects to it rather than resolving again */
    public InetAddress requireAllowed(URI uri, HostResolver resolver) {
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"https".equals(scheme) && !(allowHttp && "http".equals(scheme))) {
            throw new IllegalArgumentException("a webhook must use https unless this deployment allows http");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("a webhook needs a host");
        }
        if (!allowedHosts.isEmpty() && !allowedHosts.contains(host.toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("the webhook host is not on this deployment's outbound allowlist");
        }
        InetAddress[] addresses;
        try {
            addresses = resolver.resolve(host);
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("the webhook host does not resolve", e);
        }
        if (addresses.length == 0) {
            throw new IllegalArgumentException("the webhook host resolves to no address");
        }
        for (InetAddress address : addresses) {
            if (!allowed(address)) {
                throw new IllegalArgumentException("the webhook host resolves to a non-public address");
            }
        }
        return addresses[0];
    }

    /**
     * The same decision for a raw host, which is what an SMTP channel names instead of a URI.
     *
     * <p>The port is deliberately not part of the decision: the address is what decides whether a connection
     * leaves the deployment, and a mail server on a non-standard port is ordinary. What the caller must not do
     * is resolve the name a second time - the address this returns is the one the transport connects to, so a
     * name whose DNS answer changed between the check and the connect cannot move the connection.
     *
     * <p>The allowlist is the deployment's list of outbound hosts, and it covers this path too. It was
     * introduced for the webhook sender and its name says "outbound", not "webhook"; a deployment that names
     * the hosts its alerts may reach means that for its alerts, and a channel that names a different host is
     * asking for a reach the deployment did not grant.
     */
    @Override
    public InetAddress requireAllowedHost(String host, HostResolver resolver) {
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("an outbound host is required");
        }
        if (!allowedHosts.isEmpty() && !allowedHosts.contains(host.toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("the outbound host is not on this deployment's outbound allowlist");
        }
        InetAddress[] addresses;
        try {
            addresses = resolver.resolve(host);
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("the outbound host does not resolve", e);
        }
        if (addresses.length == 0) {
            throw new IllegalArgumentException("the outbound host resolves to no address");
        }
        for (InetAddress address : addresses) {
            if (!allowed(address)) {
                throw new IllegalArgumentException("the outbound host resolves to a non-public address");
            }
        }
        return addresses[0];
    }

    private boolean allowed(InetAddress address) {
        if (address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isMulticastAddress()) {
            return false;
        }
        if (address.isSiteLocalAddress()) {
            return allowPrivate;
        }
        if (address instanceof Inet4Address v4) {
            byte[] bytes = v4.getAddress();
            int first = bytes[0] & 0xff;
            int second = bytes[1] & 0xff;
            // 100.64.0.0/10 is carrier-grade NAT, not covered by isSiteLocalAddress.
            if (first == 100 && second >= 64 && second <= 127) {
                return allowPrivate;
            }
        }
        if (address instanceof Inet6Address v6) {
            byte[] bytes = v6.getAddress();
            // fc00::/7 is the IPv6 unique-local range.
            if ((bytes[0] & 0xfe) == 0xfc) {
                return allowPrivate;
            }
        }
        return true;
    }
}
