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
package com.lightningpom.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ProtocolContractTest {

    @Test
    void shellMetacharactersStayLiteralArguments() {
        CommandExecutionSpec spec = new CommandExecutionSpec(
                "c1", List.of("sh", "-c", "true; rm -rf /"), "build", ".", 5_000, Map.of(), List.of(), null);

        assertEquals(3, spec.argv().size());
        assertEquals("true; rm -rf /", spec.argv().get(2));
    }

    @Test
    void argvIsImmutable() {
        CommandExecutionSpec spec =
                new CommandExecutionSpec("c1", List.of("echo", "hi"), null, null, 1_000, Map.of(), List.of(), null);
        assertThrows(UnsupportedOperationException.class, () -> spec.argv().add("boom"));
    }

    @Test
    void aRootlessCommandIsExpressibleAndAnUnusableOneIsNot() {
        // A saved script has no directory in its definition; naming a root here would be a guess the machine
        // should refuse. So "no root" is a valid shape, and it is the only one without containment.
        CommandExecutionSpec rootless =
                new CommandExecutionSpec("c1", List.of("ls"), null, null, 1_000, Map.of(), List.of(), null);
        assertEquals(null, rootless.rootId());

        assertThrows(
                IllegalArgumentException.class,
                () -> new CommandExecutionSpec("c1", List.of(), "build", ".", 1_000, Map.of(), List.of(), null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new CommandExecutionSpec(
                        "c1", List.of("ls", "a\0b"), "build", ".", 1_000, Map.of(), List.of(), null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new CommandExecutionSpec(" ", List.of("ls"), "build", ".", 1_000, Map.of(), List.of(), null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new CommandExecutionSpec("c1", List.of("ls"), "build", ".", 0, Map.of(), List.of(), null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new CommandExecutionSpec("c1", List.of("ls"), "  ", ".", 1_000, Map.of(), List.of(), null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new CommandExecutionSpec("c1", List.of("ls"), "build", "a\0b", 1_000, Map.of(), List.of(), null));
    }

    @Test
    void environmentIsCopiedDefensively() {
        CommandExecutionSpec spec =
                new CommandExecutionSpec("c1", List.of("ls"), "build", ".", 1_000, Map.of("A", "B"), List.of(), null);
        assertEquals(Map.of("A", "B"), spec.environment());
    }

    @Test
    void versionCompatibilityIsMajorScoped() {
        assertTrue(ProtocolVersion.CURRENT.isCompatibleWith(new ProtocolVersion(2, 4)));
        assertTrue(ProtocolVersion.CURRENT.isCompatibleWith(new ProtocolVersion(2, 0)));
        assertFalse(ProtocolVersion.CURRENT.isCompatibleWith(new ProtocolVersion(1, 99)));
        assertFalse(ProtocolVersion.CURRENT.isCompatibleWith(new ProtocolVersion(3, 0)));
        assertFalse(ProtocolVersion.CURRENT.isCompatibleWith(new ProtocolVersion(0, 9)));
        assertFalse(ProtocolVersion.CURRENT.isCompatibleWith(null));
    }

    @Test
    void messageCodesRoundTripAndRejectUnknown() {
        for (MsgType type : MsgType.values()) {
            assertEquals(type, MsgType.fromCode(type.code()));
        }
        assertThrows(IllegalArgumentException.class, () -> MsgType.fromCode(99));
        // The code 2.0 removed stays unknown on purpose: a peer from before the cut must not find a frame it
        // can no longer honour under a name that reads as supported.
        assertThrows(IllegalArgumentException.class, () -> MsgType.fromCode(6));
    }
}
