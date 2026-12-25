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
package com.lightningpom.asset.core.docker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/**
 * The one host shape a registry key may take.
 *
 * <p>Docker's own rule is wider - its first path component counts as a registry when it holds a dot, a colon or
 * is {@code localhost}. This bound is deliberately narrower, because the value becomes a table key and a lookup
 * on every pull, so a host with a scheme or a path in it would be stored whole and rejected far away by the HTTP
 * client's URI parser.
 */
class DockerRegistryHostsTest {

    @Test
    void trimsAndLowercasesBeforeTheValueIsStored() {
        assertEquals("registry.example.com", DockerRegistryHosts.require("  Registry.Example.COM  "));
        assertEquals("localhost:5000", DockerRegistryHosts.require("LOCALHOST:5000"));
    }

    @Test
    void acceptsAHostNameAnAddressAndAPort() {
        assertEquals("registry.example.com", DockerRegistryHosts.require("registry.example.com"));
        assertEquals("127.0.0.1:5000", DockerRegistryHosts.require("127.0.0.1:5000"));
        assertEquals("registry", DockerRegistryHosts.require("registry"));
    }

    @Test
    void refusesAnEmptyValueAndOneThatIsOnlyWhitespace() {
        assertThrows(IllegalArgumentException.class, () -> DockerRegistryHosts.require(null));
        assertThrows(IllegalArgumentException.class, () -> DockerRegistryHosts.require(""));
        assertThrows(IllegalArgumentException.class, () -> DockerRegistryHosts.require("   "));
    }

    @Test
    void refusesASchemeOrAPathBecauseTheValueIsAHostNotAUrl() {
        assertThrows(IllegalArgumentException.class, () -> DockerRegistryHosts.require("https://registry.example.com"));
        assertThrows(IllegalArgumentException.class, () -> DockerRegistryHosts.require("registry.example.com/team"));
        assertThrows(IllegalArgumentException.class, () -> DockerRegistryHosts.require("-registry.example.com"));
        assertThrows(IllegalArgumentException.class, () -> DockerRegistryHosts.require("registry.example.com-"));
    }

    @Test
    void refusesAPortOutsideTheSixteenBitRangeEvenThoughFiveDigitsMatch() {
        assertThrows(IllegalArgumentException.class, () -> DockerRegistryHosts.require("registry.example.com:0"));
        assertThrows(IllegalArgumentException.class, () -> DockerRegistryHosts.require("registry.example.com:99999"));
        assertThrows(IllegalArgumentException.class, () -> DockerRegistryHosts.require("registry.example.com:"));
    }

    @Test
    void refusesAValueLongerThanTheColumnItIsStoredIn() {
        String longHost = "a".repeat(DockerRegistryHosts.MAX_CHARS + 1);
        assertThrows(IllegalArgumentException.class, () -> DockerRegistryHosts.require(longHost));
    }
}
