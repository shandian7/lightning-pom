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
package com.lightningpom.agent.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.agent.file.AgentFileRoles;
import com.lightningpom.credential.Ed25519;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class AgentSessionRetryTest {

    private static final URI NOWHERE = URI.create("ws://127.0.0.1:1" + "/api/v1/agent/session");

    @Test
    void givesUpAfterTheDeclaredAttemptsAndReportsHowManyItMade() {
        var pair = Ed25519.generate();
        ReconnectPolicy policy = new ReconnectPolicy(Duration.ofMillis(5), Duration.ofMillis(20), 0, new Random(3));

        try (var client =
                new AgentSessionClient(NOWHERE, "web-1", Ed25519.encode(pair.getPublic()), pair.getPrivate())) {
            IllegalStateException failure =
                    assertThrows(IllegalStateException.class, () -> client.connect(Duration.ofSeconds(2), 3, policy));

            assertTrue(failure.getMessage().contains("3 attempts"), failure.getMessage());
            assertTrue(failure.getCause() != null, "the last transport error should be preserved");
        }

        // Three attempts mean two waits between them, and the schedule must have been used, not skipped.
        assertEquals(2, policy.delaysIssued());
    }

    /** The decision class is pure; this one proves the retry loop actually hands its failures to it. */
    @Test
    void aRunOfFailedHandshakesReachesTheAgentsLogSink() {
        var pair = Ed25519.generate();
        List<String> warnings = new ArrayList<>();
        ReconnectPolicy policy = new ReconnectPolicy(Duration.ofMillis(5), Duration.ofMillis(20), 0, new Random(3));

        try (var client = new AgentSessionClient(
                NOWHERE,
                "web-1",
                Ed25519.encode(pair.getPublic()),
                pair.getPrivate(),
                AgentFileRoles.disabled(),
                warnings::add,
                message -> {})) {
            assertThrows(IllegalStateException.class, () -> client.connect(Duration.ofSeconds(2), 5, policy));
        }

        assertTrue(!warnings.isEmpty(), "the retry loop must hand its failures to the notice");
        assertTrue(
                warnings.get(0).contains(NOWHERE.toString()),
                "the first report names the address that is wrong: " + warnings.get(0));
        assertTrue(warnings.get(0).contains("3 failed attempts"), warnings.get(0));
    }
}
