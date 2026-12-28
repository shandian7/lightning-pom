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

/** Host-name and IP-literal syntax checks for {@link McpNetworkGuard}; never resolves DNS. */
final class McpHostSyntax {

    private McpHostSyntax() {}

    static boolean valid(String host) {
        if (!plausible(host)) {
            return false;
        }
        if (host.indexOf(':') >= 0) {
            return ipv6Literal(host);
        }
        if (!host.matches("[0-9A-Za-z.-]+")) {
            return false;
        }
        return domainHostAllowed(host);
    }

    static boolean literalCandidate(String host) {
        return host.matches("[0-9a-f:]+") || host.matches("[0-9.]+");
    }

    private static boolean plausible(String host) {
        return host != null && !host.isEmpty() && host.length() <= 253 && host.indexOf('%') < 0;
    }

    private static boolean ipv6Literal(String host) {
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

    private static boolean domainHostAllowed(String host) {
        if (McpAddressRules.isNonCanonicalNumericIPv4(host)) {
            return false;
        }
        if (host.matches("[0-9.]+")) {
            return dottedQuad(host);
        }
        // A numerical-looking legacy form must never reach the libc resolver, which accepts
        // decimal/octal/hex/short forms that URI parsing does not normalize consistently.
        return !legacyNumericForm(host) && dotBoundariesClean(host) && labelsWellFormed(host);
    }

    private static boolean dottedQuad(String host) {
        // JDK 25's ofLiteral throws for non-literal-looking numeric names. All such names are
        // handled here so legacy short/octal forms are rejected before libc can parse them.
        return host.matches("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}") && McpAddressRules.validIPv4Octets(host);
    }

    private static boolean legacyNumericForm(String host) {
        return host.matches("(?:0[xX][0-9a-fA-F]+|[0-9]+)(?:\\.(?:0[xX][0-9a-fA-F]+|[0-9]+))*");
    }

    private static boolean dotBoundariesClean(String host) {
        return !host.startsWith(".") && !host.endsWith(".") && !host.contains("..");
    }

    private static boolean labelsWellFormed(String host) {
        for (String label : host.split("\\.", -1)) {
            if (!labelWellFormed(label)) {
                return false;
            }
        }
        return true;
    }

    private static boolean labelWellFormed(String label) {
        return !label.isEmpty() && label.length() <= 63 && !label.startsWith("-") && !label.endsWith("-");
    }
}
