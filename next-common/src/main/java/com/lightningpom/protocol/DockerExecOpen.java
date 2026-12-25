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

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Asks one agent to run one program inside a container and keep a terminal attached to it.
 *
 * <p>{@code command} is argv, never a shell string. The agent hands the list to the engine as separate
 * arguments, so a quote, a semicolon or a pipe in one argument stays inside that argument instead of becoming
 * shell syntax on the machine. The limits exist because this list is the one field whose size the control
 * plane chooses: they keep a single open inside the session's frame budget and inside what an engine will
 * accept as one process.
 *
 * <p>{@code user} is the engine's {@code --user}: null or blank means the container's configured user. The
 * record keeps a blank value rather than normalising it, so a round trip through JSON is the same value both
 * ends sent; the daemon is where blank means "do not name one".
 */
public record DockerExecOpen(String requestId, String containerId, List<String> command, String user) {

    /** The engine's argv is bounded per argument and as one command line. */
    public static final int MAX_ARGS = 64;

    public static final int MAX_ARG_CHARS = 4_096;

    public static final int MAX_TOTAL_CHARS = 16_000;

    public static final int MAX_USER_CHARS = 256;

    public DockerExecOpen {
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(containerId, "containerId");
        Objects.requireNonNull(command, "command");
        if (requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
        WireText.requireWellFormed(requestId, "requestId");
        DockerActionRequest.requireContainerId(containerId);
        if (command.isEmpty()) {
            throw new IllegalArgumentException("command must name at least one argument");
        }
        if (command.size() > MAX_ARGS) {
            throw new IllegalArgumentException(
                    "command may have at most " + MAX_ARGS + " arguments, got " + command.size());
        }
        List<String> arguments = new ArrayList<>(command.size());
        int total = 0;
        for (int index = 0; index < command.size(); index++) {
            String argument = Objects.requireNonNull(command.get(index), "command[" + index + "]");
            if (argument.isEmpty()) {
                throw new IllegalArgumentException("command[" + index + "] must not be empty");
            }
            if (argument.length() > MAX_ARG_CHARS) {
                throw new IllegalArgumentException("command[" + index + "] may not exceed " + MAX_ARG_CHARS
                        + " characters, got " + argument.length());
            }
            total += argument.length();
            if (total > MAX_TOTAL_CHARS) {
                throw new IllegalArgumentException(
                        "command may not exceed " + MAX_TOTAL_CHARS + " characters in total");
            }
            WireText.requireWellFormed(argument, "command[" + index + "]");
            WireText.requireNoNul(argument, "command[" + index + "]");
            arguments.add(argument);
        }
        if (user != null) {
            if (user.length() > MAX_USER_CHARS) {
                throw new IllegalArgumentException(
                        "user may not exceed " + MAX_USER_CHARS + " characters, got " + user.length());
            }
            WireText.requireWellFormed(user, "user");
            if (!user.isBlank()) {
                // A blank user of any whitespace shape means "the container's user"; a named user may not
                // carry a control character that the engine would have to interpret.
                WireText.requireNoControl(user, "user");
            }
        }
        command = List.copyOf(arguments);
    }
}
