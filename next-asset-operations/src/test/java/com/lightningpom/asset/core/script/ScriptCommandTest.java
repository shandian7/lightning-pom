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
package com.lightningpom.asset.core.script;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.script.ScriptKind;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The ARGV body's encoding: one argument per line, no shell, and limits stated rather than guessed.
 */
class ScriptCommandTest {

    @Test
    void oneLineIsOneArgumentAndASingleTrailingNewlineIsNot() {
        assertEquals(List.of("systemctl", "restart", "api"), ScriptCommand.decode("systemctl\nrestart\napi\n"));
        assertEquals(List.of("systemctl"), ScriptCommand.decode("systemctl"));
    }

    @Test
    void spacesAndMetacharactersStayInsideTheirArgument() {
        assertEquals(List.of("printf", "%s", "a b; rm -rf /"), ScriptCommand.decode("printf\n%s\na b; rm -rf /\n"));
    }

    @Test
    void anEmptyArgumentIsRefusedRatherThanSilentlyDropped() {
        IllegalArgumentException refused =
                assertThrows(IllegalArgumentException.class, () -> ScriptCommand.decode("echo\n\necho"));
        assertEquals(
                "argv element 2 is empty; an ARGV script is one non-empty argument per line", refused.getMessage());
    }

    @Test
    void aBlankProgramAndANulAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> ScriptCommand.decode(" \necho"));
        assertThrows(IllegalArgumentException.class, () -> ScriptCommand.decode("echo\n\0"));
        assertThrows(IllegalArgumentException.class, () -> ScriptCommand.decode(""));
    }

    @Test
    void onlyTheArgvKindIsDecoded() {
        ScriptCommand.validate(ScriptKind.SHELL, "echo ${x}");
        assertThrows(IllegalArgumentException.class, () -> ScriptCommand.validate(ScriptKind.ARGV, ""));
    }

    @Test
    void aScriptOfTheArgvKindCannotCarryAnInvalidBody() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new Script(
                        UUID.randomUUID(),
                        TenantId.STANDALONE,
                        "bad",
                        "",
                        "echo\n\necho",
                        "",
                        Instant.EPOCH,
                        "operator",
                        Instant.EPOCH,
                        "operator",
                        ScriptKind.ARGV));
    }
}
