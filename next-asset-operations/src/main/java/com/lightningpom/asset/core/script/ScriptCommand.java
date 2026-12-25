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

import com.lightningpom.core.script.ScriptKind;
import java.util.ArrayList;
import java.util.List;

/**
 * The text encoding of an {@link ScriptKind#ARGV} script: one argument per line.
 *
 * <p>The encoding is deliberately plain. A JSON array would put a second parser and a second escaping rule
 * between the operator and the command; one line per argument is the same shape the command screen already
 * uses, and it is decodable with the JDK. Its limits are stated instead of guessed at: an argument may not be
 * empty and may not contain a newline, so one argument is always one line. A single trailing newline is
 * ignored because text editors append one; two trailing newlines are an empty argument and are refused.
 *
 * <p>An ARGV body is not a shell program. Nothing here quotes a value: the decoded list is handed to the
 * process builder as argv, so a value containing {@code '; rm -rf /} stays inside one argument.
 */
public final class ScriptCommand {

    private ScriptCommand() {}

    /**
     * Refuses a body this kind cannot carry, before it reaches a store.
     *
     * @throws IllegalArgumentException when an ARGV body has no arguments, an empty argument, a blank first
     *                                  argument, a NUL, or a newline inside an argument
     */
    public static void validate(ScriptKind kind, String body) {
        if (kind == ScriptKind.ARGV) {
            decode(body);
        }
    }

    /** Decodes one argument per line; the first line is the program, the rest are its arguments. */
    public static List<String> decode(String body) {
        String[] lines = body.split("\n", -1);
        int end = lines.length;
        // A text editor ends the file with one newline; that newline is not an argument. A second one is.
        if (end > 0 && lines[end - 1].isEmpty()) {
            end--;
        }
        if (end == 0) {
            throw new IllegalArgumentException("an ARGV script needs at least one argument");
        }
        List<String> argv = new ArrayList<>(end);
        for (int i = 0; i < end; i++) {
            String argument = lines[i];
            if (argument.isEmpty()) {
                throw new IllegalArgumentException("argv element " + (i + 1) + " is empty; an ARGV script is"
                        + " one non-empty argument per line");
            }
            if (argument.indexOf('\0') >= 0) {
                throw new IllegalArgumentException(
                        "argv element " + (i + 1) + " carries a NUL character," + " which cannot be an argument");
            }
            if (i == 0 && argument.isBlank()) {
                throw new IllegalArgumentException("the first argv element (the program) cannot be blank");
            }
            argv.add(argument);
        }
        return List.copyOf(argv);
    }
}
