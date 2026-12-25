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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class McpNetworkGuardTest {

    private final McpNetworkGuard strict = McpNetworkGuard.strict();

    @Test
    void rejectsUnsafeUrlsAndLegacyIpEncodings() {
        List<String> rejected = List.of(
                "ftp://example.com/mcp",
                "https://user:secret@example.com/mcp",
                "https://example.com/mcp?token=secret",
                "https://example.com/mcp#fragment",
                "https://example.com\\@evil.com/mcp",
                "https://example.com/mcp\n",
                "http://example.com/mcp",
                "https://2130706433/mcp",
                "https://0177.0.0.1/mcp",
                "https://0x7f000001/mcp",
                "https://127.1/mcp",
                "https://127.0.0.256/mcp",
                "https://example.com:99999/mcp",
                "https://example.com/%0d%0aX-Test:%20yes",
                "https://example.com/" + "a".repeat(1_100));
        for (String url : rejected) {
            McpTransportException failure =
                    assertThrows(McpTransportException.class, () -> strict.validateUrl(url), url);
            assertEquals("URL_BLOCKED", failure.category(), url);
        }
    }

    @Test
    void plainHttpAndLoopbackRequireIndependentSwitches() {
        McpNetworkGuard httpOnly = new McpNetworkGuard(new AddressPolicy(Set.of(), false, false, true));
        assertThrows(McpTransportException.class, () -> httpOnly.validateUrl("http://127.0.0.1:8080/mcp"));
        McpNetworkGuard loopbackOnly = new McpNetworkGuard(new AddressPolicy(Set.of(), false, true, false));
        assertThrows(McpTransportException.class, () -> loopbackOnly.validateUrl("http://127.0.0.1:8080/mcp"));
        McpNetworkGuard local = new McpNetworkGuard(new AddressPolicy(Set.of(), false, true, true));
        assertDoesNotThrow(() -> local.validateUrl("http://127.0.0.1:8080/mcp"));
    }

    @Test
    void blocksPrivateMetadataAndSpecialAddressesEvenWhenPrivateIsAllowed() throws Exception {
        McpNetworkGuard trustingPrivate = new McpNetworkGuard(
                new AddressPolicy(Set.of("mcp.internal", "169.254.169.254", "fd00:ec2::254"), true, true, true));
        trustingPrivate.checkAddress(InetAddress.getByName("10.20.30.40"), false);
        assertBlocked(trustingPrivate, "169.254.169.254");
        assertBlocked(trustingPrivate, "169.254.170.2");
        assertBlocked(trustingPrivate, "100.100.100.200");
        assertBlocked(trustingPrivate, "fd00:ec2::254");
        assertBlocked(strict, "127.0.0.1");
        assertBlocked(strict, "::1");
        assertBlocked(strict, "192.168.1.10");
        assertDoesNotThrow(() -> trustingPrivate.checkAddress(InetAddress.getByName("192.168.1.10"), false));
        assertBlocked(strict, "fe80::1");
        assertBlocked(strict, "0.0.0.0");
        assertBlocked(strict, "224.0.0.1");
        assertBlocked(strict, "::");
        assertBlocked(strict, "ff02::1");
    }

    @Test
    void allowedHostIsExactAndDoesNotAllowSimilarSuffix() throws Exception {
        AddressPolicy policy = new AddressPolicy(Set.of("mcp.internal"), false, false, true);
        McpNetworkGuard guard = new McpNetworkGuard(policy);
        InetAddress[] answer = {InetAddress.getByName("10.0.0.8")};
        guard.checkAddresses("mcp.internal", answer);
        assertThrows(McpTransportException.class, () -> guard.checkAddresses("mcp.internal.evil.example", answer));
        assertThrows(McpTransportException.class, () -> guard.checkAddresses("evil-mcp.internal", answer));
        assertTrue(guard.isExactAllowedHost("MCP.INTERNAL"));
        assertTrue(guard.isExactAllowedHost("mcp.internal"));
    }

    @Test
    void ipv6BracketsAreNormalizedForPolicyAndResolver() {
        AddressPolicy policy = new AddressPolicy(Set.of("[FD00::1]"), false, false, true);
        assertEquals(Set.of("fd00::1"), policy.allowedHosts());
        assertTrue(policy.allowsExactHost("fd00::1"));
        assertTrue(policy.allowsExactHost("[fd00::1]".replaceAll("^\\[|\\]$", "")));
        assertEquals("fd00::1", McpNetworkGuard.normalizeHost("[FD00::1]"));
    }

    @Test
    void resolverRejectsOneForbiddenRecordInACompleteAnswer() throws Exception {
        InetAddress publicAddress = InetAddress.getByName("93.184.216.34");
        InetAddress privateAddress = InetAddress.getByName("10.0.0.9");
        GuardedDnsResolver bad =
                new GuardedDnsResolver(strict, host -> new InetAddress[] {publicAddress, privateAddress});
        McpTransportException failure = assertThrows(McpTransportException.class, () -> bad.resolve("mcp.example"));
        assertEquals("URL_BLOCKED", failure.category());

        GuardedDnsResolver good = new GuardedDnsResolver(strict, host -> new InetAddress[] {publicAddress});
        assertEquals(publicAddress, good.resolve("mcp.example")[0]);
        assertEquals("mcp.example", good.resolveCanonicalHostname("MCP.Example"));
    }

    private static void assertBlocked(McpNetworkGuard guard, String literal) throws UnknownHostException {
        assertThrows(
                McpTransportException.class, () -> guard.checkAddress(InetAddress.getByName(literal), false), literal);
    }
}
