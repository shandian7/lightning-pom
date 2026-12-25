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
package com.lightningpom.pipeline.core.port;

import static com.lightningpom.core.port.FilePullGateway.FilePull;
import static com.lightningpom.core.port.FilePushGateway.FilePush;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.protocol.OpaqueBytes;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/**
 * The port record is the control plane's own admission point, so a name that could not be acted on has to be
 * refused here rather than after a handshake. Each refusal also has to name the field it is refusing: an
 * operator looking at a 400 needs to know which of four inputs was the problem.
 */
class TransferRequestTest {

    private static final OpaqueBytes SHA = OpaqueBytes.fromHex("a".repeat(64));
    private static final String ID = "0b9a0d3f-1c2e-4a5b-8d7c-6e5f4a3b2c1d";

    @Test
    void aWellFormedPushAndPullAreAcceptedWithoutCeremony() {
        assertEquals(
                ID,
                new FilePush(ID, Path.of("target", "a.jar"), "apps", "deploy/a.jar", 4_096, SHA, false).transferId());
        assertEquals(
                "deploy/a.jar", new FilePull(ID, "apps", "deploy/a.jar", Path.of("target", "a.jar")).relativePath());
    }

    @Test
    void everyBlankFieldIsRefusedUnderItsOwnName() {
        for (String blank : new String[] {null, "", "   "}) {
            assertRefused(blank, "transferId");
            assertRefused(blank, "rootId");
            assertRefused(blank, "relativePath");
        }
    }

    @Test
    void aControlCharacterIsRefusedRatherThanSentAroundTheWorld() {
        for (String hostile : new String[] {"logs/a\r\nb.log", "logs/a\u0000.log", "logs/a\u001fb.log"}) {
            IllegalArgumentException push = assertThrows(
                    IllegalArgumentException.class,
                    () -> new FilePush(ID, Path.of("target", "a.jar"), "apps", hostile, 4_096, SHA, false));
            assertTrue(push.getMessage().contains("control characters"), push.getMessage());

            assertThrows(
                    IllegalArgumentException.class,
                    () -> new FilePull(ID, "apps", hostile, Path.of("target", "a.jar")));

            assertThrows(
                    IllegalArgumentException.class,
                    () -> new FilePush(ID, Path.of("target", "a.jar"), hostile, "deploy/a.jar", 4_096, SHA, false));
        }
    }

    /**
     * The destination of a pull is a file path the receiver publishes by rename. A path that names no file at
     * all would fail as an {@code IOException} deep inside the gateway, so the record refuses it by name.
     *
     * <p>What is deliberately <em>not</em> checked: a destination that is an existing directory. The rename
     * fails visibly in that case, and guessing which trailing slashes were meant as directories would refuse
     * legitimate paths to stop an error that already reports itself.
     */
    @Test
    void aDestinationThatNamesNoFileIsNotADestination() {
        IllegalArgumentException failure = assertThrows(
                IllegalArgumentException.class, () -> new FilePull(ID, "apps", "logs/a.log", Path.of("/")));

        assertTrue(failure.getMessage().contains("not a directory"), failure.getMessage());
    }

    private static void assertRefused(String value, String field) {
        if ("transferId".equals(field)) {
            assertNamed(
                    IllegalArgumentException.class,
                    () -> new FilePush(value, Path.of("x"), "apps", "a.jar", 4_096, SHA, false),
                    field);
            assertNamed(
                    IllegalArgumentException.class, () -> new FilePull(value, "apps", "a.jar", Path.of("x")), field);
            return;
        }
        if ("rootId".equals(field)) {
            assertNamed(
                    IllegalArgumentException.class,
                    () -> new FilePush(ID, Path.of("x"), value, "a.jar", 4_096, SHA, false),
                    field);
            assertNamed(IllegalArgumentException.class, () -> new FilePull(ID, value, "a.jar", Path.of("x")), field);
            return;
        }
        assertNamed(
                IllegalArgumentException.class,
                () -> new FilePush(ID, Path.of("x"), "apps", value, 4_096, SHA, false),
                field);
        assertNamed(IllegalArgumentException.class, () -> new FilePull(ID, "apps", value, Path.of("x")), field);
    }

    private static void assertNamed(Class<IllegalArgumentException> expected, Runnable call, String field) {
        IllegalArgumentException failure = assertThrows(expected, call::run);
        assertTrue(failure.getMessage().startsWith(field), field + " -> " + failure.getMessage());
    }

    /**
     * The two numbers a push declares are its contract with the receiver, so a malformed pair is refused
     * here rather than sent: an empty file has no blocks to acknowledge and no terminal to answer with, and
     * a digest that is not 32 bytes cannot be a SHA-256 whatever it is a digest of.
     */
    @Test
    void aPushThatCannotBeDeclaredProperlyIsNotARequest() {
        assertTrue(assertThrows(
                        IllegalArgumentException.class,
                        () -> new FilePush(ID, Path.of("x"), "apps", "a.jar", 0, SHA, false))
                .getMessage()
                .contains("nothing to push"));
        assertTrue(assertThrows(
                        IllegalArgumentException.class,
                        () -> new FilePush(ID, Path.of("x"), "apps", "a.jar", -5, SHA, false))
                .getMessage()
                .contains("nothing to push"));
        assertTrue(assertThrows(
                        IllegalArgumentException.class,
                        () -> new FilePush(ID, Path.of("x"), "apps", "a.jar", 10, OpaqueBytes.fromHex("abcd"), false))
                .getMessage()
                .contains("32 bytes"));
    }
}
