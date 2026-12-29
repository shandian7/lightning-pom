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

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.List;

/** CIDR constants and address predicates of {@link McpNetworkGuard}. */
final class McpAddressRules {

    private McpAddressRules() {}

    static final List<Cidr4> ALWAYS_BLOCKED_V4 = List.of(
            cidr4("0.0.0.0", 8), // "this network", including 0.0.0.0
            cidr4("192.0.0.0", 24), // IETF protocol assignments
            cidr4("192.0.2.0", 24), // TEST-NET-1
            cidr4("192.88.99.0", 24), // deprecated 6to4 relay anycast
            cidr4("198.18.0.0", 15), // benchmarking
            cidr4("198.51.100.0", 24), // TEST-NET-2
            cidr4("203.0.113.0", 24), // TEST-NET-3
            cidr4("224.0.0.0", 4), // multicast
            cidr4("240.0.0.0", 4)); // reserved + limited broadcast
    static final List<Cidr4> LOCAL_V4 = List.of(
            cidr4("10.0.0.0", 8),
            cidr4("100.64.0.0", 10), // carrier-grade NAT
            cidr4("169.254.0.0", 16),
            cidr4("172.16.0.0", 12),
            cidr4("192.168.0.0", 16));
    static final byte[] METADATA_V4_1 = {-87, -2, -87, -2}; // 169.254.169.254
    static final byte[] METADATA_V4_2 = {-87, -2, -86, 2}; // 169.254.170.2 ECS
    static final byte[] METADATA_V4_3 = {100, 100, 100, -56}; // 100.100.100.200 Alibaba

    static boolean isNonCanonicalNumericIPv4(String host) {
        if (!host.matches("[0-9.]+")) {
            return false;
        }
        return !host.matches("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}") || !validIPv4Octets(host);
    }

    static boolean validIPv4Octets(String host) {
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

    static boolean isCloudMetadata(InetAddress address) {
        byte[] v4 = mappedIPv4(address);
        if (v4.length > 0) {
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

    static boolean isPermanentlyReserved(InetAddress address) {
        byte[] v4 = mappedIPv4(address);
        if (v4.length > 0) {
            return isReservedV4(v4);
        }
        if (!(address instanceof Inet6Address)) {
            return true;
        }
        return isReservedV6(address.getAddress());
    }

    private static boolean isReservedV4(byte[] v4) {
        for (Cidr4 cidr : ALWAYS_BLOCKED_V4) {
            if (cidr.contains(v4)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isReservedV6(byte[] b) {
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
        if (isDiscardOnly(b)) {
            return true; // 100::/64 discard-only
        }
        return prefix(b, 0x20, 0x02, 16); // 2002::/16 6to4; embedded IPv4 is not a safe direct route
    }

    private static boolean isDiscardOnly(byte[] b) {
        if (!prefix(b, 0x01, 0x00, 32)) {
            return false;
        }
        for (int i = 4; i < 12; i++) {
            if (b[i] != 0) {
                return false;
            }
        }
        return true;
    }

    static boolean isLocalPrivate(InetAddress address) {
        byte[] v4 = mappedIPv4(address);
        if (v4.length > 0) {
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

    static boolean looksGlobalUnicastV6(byte[] b) {
        // 2000::/3 is the global unicast allocation. Everything else (including IPv4-compatible
        // ::/96, 6bone and site-local fec0::/10) stays denied even under the private-address switch.
        return (b[0] & 0xe0) == 0x20;
    }

    /** Returns normalized IPv4 bytes, or an empty array when the address has no IPv4 form. */
    static byte[] mappedIPv4(InetAddress address) {
        if (address instanceof Inet4Address) {
            return address.getAddress();
        }
        byte[] b = address.getAddress();
        if (b.length != 16) {
            return new byte[0];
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
        return new byte[0];
    }

    static boolean isZero(byte[] b) {
        for (byte value : b) {
            if (value != 0) {
                return false;
            }
        }
        return true;
    }

    static boolean prefix(byte[] address, int first, int second, int bits) {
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

    static Cidr4 cidr4(String network, int prefix) {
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

    static McpTransportException blocked() {
        return new McpTransportException(McpTransportException.Category.URL_BLOCKED);
    }

    record Cidr4(int network, int mask) {
        boolean contains(byte[] bytes) {
            int value = ((bytes[0] & 0xff) << 24)
                    | ((bytes[1] & 0xff) << 16)
                    | ((bytes[2] & 0xff) << 8)
                    | (bytes[3] & 0xff);
            return (value & mask) == network;
        }
    }
}
