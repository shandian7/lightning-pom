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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The interactive-exec frames as a contract: what a peer may ask, what an answer may carry, and which strings
 * the transport could not encode.
 *
 * <p>The command list is the one field whose size the control plane chooses before any engine sees it, so its
 * three ceilings are measured here rather than trusted to a caller. The output and input ceilings are the other
 * half of the frame-budget argument: characters, not bytes, because the text is what JSON carries.
 */
class DockerExecProtocolTest {

    @Test
    void anExecOpenCarriesArgvAndOwnsItsCopy() {
        assertThrows(NullPointerException.class, () -> new DockerExecOpen(null, "web-1", List.of("sh"), null));
        assertThrows(NullPointerException.class, () -> new DockerExecOpen("r1", null, List.of("sh"), null));
        assertThrows(NullPointerException.class, () -> new DockerExecOpen("r1", "web-1", null, null));
        assertThrows(IllegalArgumentException.class, () -> new DockerExecOpen(" ", "web-1", List.of("sh"), null));
        assertThrows(IllegalArgumentException.class, () -> new DockerExecOpen("r1", "a/b", List.of("sh"), null));
        assertThrows(IllegalArgumentException.class, () -> new DockerExecOpen("r1", "-web", List.of("sh"), null));
        assertThrows(IllegalArgumentException.class, () -> new DockerExecOpen("r1", "web-1", List.of(), null));
        assertThrows(
                NullPointerException.class, () -> new DockerExecOpen("r1", "web-1", Arrays.asList("sh", null), null));
        assertThrows(IllegalArgumentException.class, () -> new DockerExecOpen("r1", "web-1", List.of("sh", ""), null));

        List<String> arguments = new ArrayList<>(List.of("sh", "-c", "printf '%s' \"$HOME\""));
        DockerExecOpen open = new DockerExecOpen("r1", "web-1", arguments, "1000:1000");
        arguments.clear();

        assertEquals("r1", open.requestId());
        assertEquals("web-1", open.containerId());
        assertEquals(
                List.of("sh", "-c", "printf '%s' \"$HOME\""),
                open.command(),
                "the record owns its argv; a later mutation of the caller's list is not this request");
        assertEquals("1000:1000", open.user());
    }

    @Test
    void anExecCommandIsBoundedPerArgumentAndInTotal() {
        assertEquals(64, DockerExecOpen.MAX_ARGS);
        assertEquals(4_096, DockerExecOpen.MAX_ARG_CHARS);
        assertEquals(16_000, DockerExecOpen.MAX_TOTAL_CHARS);
        assertThrows(
                IllegalArgumentException.class,
                () -> new DockerExecOpen("r1", "web-1", Collections.nCopies(65, "x"), null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new DockerExecOpen("r1", "web-1", List.of("x".repeat(4_097)), null));

        // Three maximal arguments still fit; the fourth crosses the total even though no single one did.
        List<String> fourMaximal = List.of("x".repeat(4_096), "x".repeat(4_096), "x".repeat(4_096), "x".repeat(4_096));
        assertThrows(
                IllegalArgumentException.class,
                () -> new DockerExecOpen("r1", "web-1", fourMaximal, null),
                "the total is a separate ceiling from the per-argument one");

        List<String> exactTotal = List.of("x".repeat(4_096), "x".repeat(4_096), "x".repeat(4_096), "x".repeat(3_712));
        DockerExecOpen atLimit = new DockerExecOpen("r1", "web-1", exactTotal, null);
        assertEquals(16_000, atLimit.command().stream().mapToInt(String::length).sum());
        assertThrows(
                IllegalArgumentException.class,
                () -> new DockerExecOpen(
                        "r1",
                        "web-1",
                        List.of("x".repeat(4_096), "x".repeat(4_096), "x".repeat(4_096), "x".repeat(3_713)),
                        null),
                "one character past the total is refused");

        DockerExecOpen sixtyFour = new DockerExecOpen("r1", "web-1", Collections.nCopies(64, "x"), null);
        assertEquals(64, sixtyFour.command().size(), "the argument-count limit is inclusive");
    }

    @Test
    void anExecOpenRefusesTextUtf8CouldNotEncodeAndKeepsAUserOptional() {
        String loneHigh = String.valueOf(Character.MIN_HIGH_SURROGATE);
        String loneLow = String.valueOf(Character.MIN_LOW_SURROGATE);
        assertThrows(
                IllegalArgumentException.class,
                () -> new DockerExecOpen("r1", "web-1", List.of("ok" + loneHigh), null));
        assertThrows(IllegalArgumentException.class, () -> new DockerExecOpen("r1", "web-1", List.of(loneLow), null));
        assertThrows(
                IllegalArgumentException.class,
                () -> new DockerExecOpen("r1", "web-1", List.of("ok\u0000no"), null),
                "a NUL cannot travel through argv");
        assertEquals(
                "ok".length() + "😀".length(),
                new DockerExecOpen("r1", "web-1", List.of("ok😀"), null)
                        .command()
                        .getFirst()
                        .length(),
                "a surrogate pair is well-formed text, not two unpaired halves");

        assertNull(new DockerExecOpen("r1", "web-1", List.of("sh"), null).user());
        assertEquals("", new DockerExecOpen("r1", "web-1", List.of("sh"), "").user());
        assertEquals(" ", new DockerExecOpen("r1", "web-1", List.of("sh"), " ").user());
        assertEquals(
                "\t",
                new DockerExecOpen("r1", "web-1", List.of("sh"), "\t").user(),
                "every blank shape means the engine's default, so none of them is an invalid user");
        assertEquals(
                "x".repeat(DockerExecOpen.MAX_USER_CHARS),
                new DockerExecOpen("r1", "web-1", List.of("sh"), "x".repeat(DockerExecOpen.MAX_USER_CHARS)).user());
        assertThrows(
                IllegalArgumentException.class,
                () -> new DockerExecOpen("r1", "web-1", List.of("sh"), "x".repeat(DockerExecOpen.MAX_USER_CHARS + 1)));
        assertThrows(
                IllegalArgumentException.class,
                () -> new DockerExecOpen("r1", "web-1", List.of("sh"), "root\nother"),
                "a user is one name, not a line of its own");
    }

    @Test
    void anExecOutputIsBoundWellFormedAndNamesItsPipe() {
        assertThrows(NullPointerException.class, () -> new DockerExecOutput(null, DockerExecStream.STDOUT, "x"));
        assertThrows(NullPointerException.class, () -> new DockerExecOutput("r1", null, "x"));
        assertThrows(NullPointerException.class, () -> new DockerExecOutput("r1", DockerExecStream.STDOUT, null));
        assertThrows(IllegalArgumentException.class, () -> new DockerExecOutput(" ", DockerExecStream.STDOUT, "x"));
        assertThrows(IllegalArgumentException.class, () -> new DockerExecOutput("r1", DockerExecStream.STDOUT, ""));
        assertThrows(
                IllegalArgumentException.class,
                () -> new DockerExecOutput(
                        "r1", DockerExecStream.STDOUT, "x".repeat(DockerExecOutput.MAX_TEXT_CHARS + 1)));
        String loneHigh = String.valueOf(Character.MIN_HIGH_SURROGATE);
        assertThrows(
                IllegalArgumentException.class,
                () -> new DockerExecOutput("r1", DockerExecStream.STDOUT, "ok" + loneHigh));

        DockerExecOutput stderr = new DockerExecOutput("r1", DockerExecStream.STDERR, "oops\n");
        assertEquals("r1", stderr.requestId());
        assertEquals(DockerExecStream.STDERR, stderr.stream());
        assertEquals("oops\n", stderr.text());
        assertEquals(
                DockerExecOutput.MAX_TEXT_CHARS,
                new DockerExecOutput("r1", DockerExecStream.STDOUT, "x".repeat(DockerExecOutput.MAX_TEXT_CHARS))
                        .text()
                        .length(),
                "the text limit is inclusive");
        assertEquals(
                "😀",
                new DockerExecOutput("r1", DockerExecStream.STDOUT, "😀").text(),
                "a surrogate pair survives the record");
        assertEquals(
                List.of("STDOUT", "STDERR"),
                Arrays.stream(DockerExecStream.values()).map(Enum::name).toList());
    }

    @Test
    void anExecInputAllowsTerminalControlButNotMalformedUtf8() {
        assertThrows(NullPointerException.class, () -> new DockerExecInput(null, "x"));
        assertThrows(NullPointerException.class, () -> new DockerExecInput("r1", null));
        assertThrows(IllegalArgumentException.class, () -> new DockerExecInput(" ", "x"));
        assertThrows(IllegalArgumentException.class, () -> new DockerExecInput("r1", ""));
        assertThrows(
                IllegalArgumentException.class,
                () -> new DockerExecInput("r1", "x".repeat(DockerExecInput.MAX_TEXT_CHARS + 1)));
        assertThrows(
                IllegalArgumentException.class, () -> new DockerExecInput("r1", "ok" + Character.MIN_LOW_SURROGATE));

        String escape = "\u001b[A";
        assertEquals(escape, new DockerExecInput("r1", escape).text(), "an arrow key is control bytes, not prose");
        assertEquals(
                DockerExecInput.MAX_TEXT_CHARS,
                new DockerExecInput("r1", "x".repeat(DockerExecInput.MAX_TEXT_CHARS))
                        .text()
                        .length());
    }

    @Test
    void closeExitAndCancelNameTheirSessionAndExitCodeIsAlwaysAnInt() {
        assertThrows(NullPointerException.class, () -> new DockerExecClose(null));
        assertThrows(IllegalArgumentException.class, () -> new DockerExecClose(" "));
        assertEquals("r1", new DockerExecClose("r1").requestId());

        assertThrows(NullPointerException.class, () -> new DockerExecExit(null, 0));
        assertThrows(IllegalArgumentException.class, () -> new DockerExecExit(" ", 0));
        assertEquals(0, new DockerExecExit("r1", 0).exitCode());
        assertEquals(137, new DockerExecExit("r1", 137).exitCode());
        assertEquals(
                DockerExecExit.UNKNOWN_EXIT_CODE,
                new DockerExecExit("r1", DockerExecExit.UNKNOWN_EXIT_CODE).exitCode(),
                "an unknown code after a stop is still a code the frame can carry");
        assertEquals(-1, DockerExecExit.UNKNOWN_EXIT_CODE);

        assertThrows(NullPointerException.class, () -> new DockerExecCancel(null));
        assertThrows(IllegalArgumentException.class, () -> new DockerExecCancel(" "));
        assertEquals("r1", new DockerExecCancel("r1").requestId());
    }

    @Test
    void theExecFramesAreAppendedWithoutReusingANumber() {
        assertEquals(37, MsgType.DOCKER_EXEC_OPEN.code());
        assertEquals(38, MsgType.DOCKER_EXEC_OUTPUT.code());
        assertEquals(39, MsgType.DOCKER_EXEC_INPUT.code());
        assertEquals(40, MsgType.DOCKER_EXEC_CLOSE.code());
        assertEquals(41, MsgType.DOCKER_EXEC_EXIT.code());
        assertEquals(42, MsgType.DOCKER_EXEC_CANCEL.code());
        assertEquals(36, MsgType.DOCKER_LOG_CANCEL.code(), "the new group starts after the last shipped frame");
        assertTrue(MsgType.DOCKER_EXEC_CANCEL.code() > MsgType.DOCKER_LOG_CANCEL.code());
    }
}
