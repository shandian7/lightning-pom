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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The one rulebook for the environment a peer may ask for.
 *
 * <p>The refusals worth pinning are the ones a leak-shaped rule does not see: {@code LD_PRELOAD} names no
 * secret and still decides what the process loads, and a name the platform keeps for itself is not a secret
 * either - it is a rename from the outside.
 */
class EnvironmentPolicyTest {

    private static final String SERVICE = UUID.randomUUID().toString();
    private static final String AGENT = UUID.randomUUID().toString();

    @Test
    void aLegalNameIsAcceptedAndTheAnswerIsImmutable() {
        Map<String, String> checked = EnvironmentPolicy.checked(Map.of("PATH", "/usr/bin"));

        assertEquals(Map.of("PATH", "/usr/bin"), checked);
        assertThrows(UnsupportedOperationException.class, () -> checked.put("OTHER", "x"));
    }

    @Test
    void aNameThatIsNotAShellNameIsRefused() {
        for (String name : List.of("", "1LEADING", "HAS-DASH", "HAS SPACE", "HAS.DOT")) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> EnvironmentPolicy.checked(Map.of(name, "value")),
                    () -> "the name " + name + " is not a variable name");
        }
    }

    @Test
    void thePlatformKeepsItsOwnPrefix() {
        assertThrows(
                IllegalArgumentException.class,
                () -> EnvironmentPolicy.checked(Map.of("LIGHTNINGPOM_SERVER", "ws://elsewhere")),
                "the platform's own settings are not a peer's to set");
        assertThrows(
                IllegalArgumentException.class,
                () -> EnvironmentPolicy.checked(Map.of("lightningpom_server", "ws://elsewhere")),
                "the name is read through a relaxed binding, so the case does not make it a different name");
        assertEquals(
                Map.of("LIGHTNINGPOM", "x"),
                EnvironmentPolicy.checked(Map.of("LIGHTNINGPOM", "x")),
                "the reserved prefix is the underscore and what follows it");
    }

    @Test
    void theEntryCountIsCapped() {
        Map<String, String> legal = new LinkedHashMap<>();
        for (int index = 0; index < EnvironmentPolicy.MAX_ENTRIES; index++) {
            legal.put("K" + index, "v");
        }
        assertEquals(
                EnvironmentPolicy.MAX_ENTRIES, EnvironmentPolicy.checked(legal).size());

        Map<String, String> tooMany = new LinkedHashMap<>(legal);
        tooMany.put("K" + EnvironmentPolicy.MAX_ENTRIES, "v");
        assertThrows(IllegalArgumentException.class, () -> EnvironmentPolicy.checked(tooMany));
    }

    @Test
    void aValueIsCappedAndSoIsTheWholeEnvironment() {
        assertThrows(
                IllegalArgumentException.class,
                () -> EnvironmentPolicy.checked(Map.of("K", "x".repeat(EnvironmentPolicy.MAX_VALUE_CHARS + 1))));

        Map<String, String> legalEach = new LinkedHashMap<>();
        for (int index = 0; index < EnvironmentPolicy.MAX_ENTRIES; index++) {
            legalEach.put("K" + index, "x".repeat(EnvironmentPolicy.MAX_VALUE_CHARS));
        }
        assertThrows(
                IllegalArgumentException.class,
                () -> EnvironmentPolicy.checked(legalEach),
                "every entry is legal on its own and the whole is not");
    }

    @Test
    void aValueWithANulIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> EnvironmentPolicy.checked(Map.of("K", "a\0b")));
    }

    @Test
    void anAbsentEnvironmentIsAnEmptyOne() {
        assertTrue(EnvironmentPolicy.checked(null).isEmpty());
        assertTrue(EnvironmentPolicy.checked(Map.of()).isEmpty());
    }

    @Test
    void everyEnvironmentCarryingFrameObeysTheSameRule() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new ServiceDefinitionPayload(
                        SERVICE,
                        AGENT,
                        "worker",
                        ServiceRunMode.FILE,
                        null,
                        null,
                        null,
                        "true",
                        null,
                        "/tmp",
                        Map.of("LIGHTNINGPOM_SERVER", "ws://elsewhere"),
                        ServiceRestartPolicy.ON_FAILURE,
                        false,
                        1024,
                        1,
                        1));
        assertThrows(
                IllegalArgumentException.class,
                () -> new CommandExecutionSpec(
                        "c-1",
                        List.of("true"),
                        "build",
                        ".",
                        1000,
                        Map.of("LIGHTNINGPOM_SERVER", "ws://elsewhere"),
                        List.of(),
                        null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new CommandExecutionSpec(
                        "c-1", List.of("true"), "build", ".", 1000, Map.of("NOT-A-NAME", "x"), List.of(), null));
    }
}
