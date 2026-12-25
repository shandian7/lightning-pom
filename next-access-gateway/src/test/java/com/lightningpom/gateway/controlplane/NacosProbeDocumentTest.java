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
package com.lightningpom.gateway.controlplane;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * The one rule {@code ClusterConfigOnNacosTest} needs to publish a probe it can later find again, pinned where
 * a build can actually run it.
 *
 * <p>The live class is gated on {@code LIGHTNINGPOM_NACOS_ADDR} and is visibly skipped without a server, so a rule
 * that lives only inside it is a rule nobody checks on an ordinary run. This rule earned its own test the hard
 * way: measured against a real Nacos whose {@code lightningpom.yaml} did not end with a newline, the probe was
 * concatenated onto the last value instead of onto a new line, and the live test then failed its assertion for
 * a reason unrelated to what it tests — a red that would have sent the next reader looking at authentication.
 */
class NacosProbeDocumentTest {

    private static final String PROBE_KEY = "lightningpom.nacos.probe:";

    @Test
    void aDocumentThatDoesNotEndWithALineSeparatorIsGivenOneBeforeTheProbe() {
        String merged = ClusterConfigOnNacosTest.mergedInto("t4b.probe: value-from-live-nacos");

        assertEquals(
                2,
                merged.lines().count(),
                () -> "the probe has to be a line of its own or it becomes part of the previous value: " + merged);
        assertTrue(
                merged.lines().toList().get(1).startsWith(PROBE_KEY),
                () -> "the second line should be the probe, and it is: " + merged);
        assertFalse(
                merged.contains("value-from-live-nacos" + PROBE_KEY),
                "this is the exact fusion the live server produced before the separator was guaranteed");
    }

    @Test
    void aDocumentThatAlreadyEndsWithALineSeparatorIsNotGivenTwo() {
        String merged =
                ClusterConfigOnNacosTest.mergedInto("t4b.probe: value-from-live-nacos" + System.lineSeparator());

        assertEquals(2, merged.lines().count(), "a blank line in the middle is a document the operator did not write");
    }

    @Test
    void aNamespaceWithNothingToPreserveCarriesOnlyTheProbe() {
        assertEquals(1, ClusterConfigOnNacosTest.mergedInto(null).lines().count());
        assertTrue(ClusterConfigOnNacosTest.mergedInto(null).startsWith(PROBE_KEY));
        assertTrue(
                ClusterConfigOnNacosTest.mergedInto("").startsWith(PROBE_KEY),
                "an empty document is the empty case, not a document that needs a separator in front");
    }
}
