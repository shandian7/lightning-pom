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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CommandExecutionSpecTest {

    private static CommandExecutionSpec spec(String rootId, String relative, Map<String, String> env) {
        return new CommandExecutionSpec("c1", List.of("ls", "-l"), rootId, relative, 5_000, env, List.of(), null);
    }

    @Test
    void aRootIsOptionalButNeverBlank() {
        // A saved script has no directory in its definition; inventing one here would be a guess. So the
        // absence of a root is a valid shape - the documented exception, not a silent bypass.
        assertEquals(null, spec(null, null, Map.of()).rootId());
        assertEquals(null, spec(null, ".", Map.of()).rootId());
        assertThrows(IllegalArgumentException.class, () -> spec(" ", ".", Map.of()));
        assertThrows(IllegalArgumentException.class, () -> spec("build", "a\0b", Map.of()));
        // An empty or absent relative path means the root itself; the agent resolves it there.
        assertEquals("", spec("build", "", Map.of()).relativePath());
        assertEquals(null, spec("build", null, Map.of()).relativePath());
    }

    @Test
    void theEnvironmentPassesTheSharedRulebook() {
        // The protocol checks shape and the reserved prefix. Semantic injection names such as LD_PRELOAD are
        // rejected on the agent, whose hard-deny list is the boundary - see ExecutionEnvironmentTest.
        assertThrows(
                IllegalArgumentException.class,
                () -> spec("build", ".", Map.of("LIGHTNINGPOM_ENROLLMENT_CODE", "secret")));
        assertThrows(IllegalArgumentException.class, () -> spec("build", ".", Map.of("bad-name", "v")));
    }

    @Test
    void pathPrependIsBounded() {
        java.util.List<String> tooMany = new java.util.ArrayList<>();
        for (int i = 0; i < 17; i++) {
            tooMany.add("/opt/bin" + i);
        }
        assertThrows(
                IllegalArgumentException.class,
                () -> new CommandExecutionSpec("c1", List.of("ls"), "build", ".", 5_000, Map.of(), tooMany, null));
        // Absoluteness and ownership are the agent's job; the wire only bounds the shape.
        CommandExecutionSpec ok = new CommandExecutionSpec(
                "c1", List.of("ls"), "build", ".", 5_000, Map.of(), List.of("relative/bin"), null);
        assertEquals(List.of("relative/bin"), ok.pathPrepend());
    }

    @Test
    void aMissingPolicyIdGetsTheDefault() {
        assertEquals(
                CommandExecutionSpec.DEFAULT_POLICY_ID,
                spec("build", ".", Map.of()).policyId());
    }

    @Test
    void collectionsAreDefensivelyCopied() {
        List<String> prepend = new java.util.ArrayList<>(List.of("/opt/bin"));
        Map<String, String> env = new java.util.HashMap<>(Map.of("A", "B"));
        CommandExecutionSpec built =
                new CommandExecutionSpec("c1", List.of("ls"), "build", ".", 5_000, env, prepend, null);
        prepend.add("/evil");
        env.put("C", "D");
        assertEquals(1, built.pathPrepend().size());
        assertEquals(Map.of("A", "B"), built.environment());
        assertTrue(built.policyId().startsWith("exec-policy/"));
    }
}
