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

import com.lightningpom.agent.exec.ExecutionPolicy;
import com.lightningpom.agent.exec.ProcessLauncher;
import com.lightningpom.protocol.ServiceDefinitionPayload;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Turns a service definition into the argv that starts its process. The three run modes are three real
 * launchers, not one shell command wearing a label:
 *
 * <ul>
 *   <li>{@code JAR} runs the agent's own JVM binary with {@code -cp <workingDirectory>/*:<workingDirectory>} and
 *       the definition's {@code mainClass}; the working directory is the per-service lib directory, so its jars
 *       and loose classes are the classpath. {@code jvmArgs} and {@code args} are tokenized into an argv vector,
 *       never handed to a shell.
 *   <li>{@code FILE} runs {@code sh -c <command>} — an arbitrary executable command line.
 *   <li>{@code SCRIPT} runs {@code sh -c <command>} where {@code command} is the script body the control plane
 * rendered from the script library before sending (the same {@code sh -c} shape dispatch uses).
 * </ul>
 *
 * <p>Output is not discarded here any more: {@link AgentServiceWorker} opens the service's log sink
 * and pumps both streams into it, because a {@code redirectOutput(file)} cannot rotate a file the child still
 * holds open. {@code runAsUser} is refused by omission — the child runs as the agent's own user, and a root
 * agent is refused here rather than silently launching root children.
 */
final class ServiceLaunchers {

    private static final System.Logger LOG = System.getLogger(ServiceLaunchers.class.getName());

    private ServiceLaunchers() {}

    /**
     * Starts the service's process through the same policy a dispatched command goes through.
     *
     * <p>The definition's working directory used to be taken as given: {@code Path.of(...)} straight into
     * {@code builder.directory(...)}. That made the command channel's containment the locked door with the
     * window open - a service definition could name any absolute directory on the machine, and the same
     * process that refused a command's path would happily start a service there. Both faces now go through
     * the one policy: the directory is resolved against this machine's execution roots (with the same symlink,
     * owner and writability checks), the environment is assembled locally rather than inherited, and a refusal
     * is a terminal answer rather than a silent fallback.
     *
     * <p>The after-start check rides along because the window between resolving a directory and the child
     * using it is one the policy can only detect, never prevent. A caller that started the process itself
     * could forget it; here it cannot.
     */
    static Process start(ServiceDefinitionPayload definition, ExecutionPolicy policy) throws IOException {
        requireNonRoot();
        ExecutionPolicy.Decision decision = policy.decide(definition.workingDirectory(), definition.environment());
        if (decision.wouldRefuse()) {
            LOG.log(
                    System.Logger.Level.WARNING,
                    "the execution policy would refuse this service launch (" + decision.refusalCode() + " "
                            + decision.refusalField() + "): " + decision.refusalReason());
        }
        return ProcessLauncher.start(argv(definition), decision, policy);
    }

    static List<String> argv(ServiceDefinitionPayload definition) {
        return switch (definition.runMode()) {
            case JAR -> {
                List<String> argv = new ArrayList<>();
                argv.add(javaBinary());
                argv.addAll(tokenize(definition.jvmArgs()));
                argv.add("-cp");
                argv.add(definition.workingDirectory() + "/*" + File.pathSeparator + definition.workingDirectory());
                argv.add(definition.mainClass());
                argv.addAll(tokenize(definition.args()));
                yield List.copyOf(argv);
            }
            case FILE, SCRIPT -> List.of("sh", "-c", definition.command());
        };
    }

    /** The JVM the agent itself runs on is a java binary that exists; fall back to PATH only if it is unnamed. */
    private static String javaBinary() {
        return ProcessHandle.current().info().command().orElse("java");
    }

    static void requireNonRoot() {
        com.lightningpom.agent.exec.ExecUser.requireNonRoot();
    }

    /**
     * Splits launch arguments on whitespace, grouping single- and double-quoted spans into one argument. There is
     * no backslash escaping and no shell expansion: a quote opens a span and the next matching quote closes it, so
     * an unclosed quote is refused rather than guessed at.
     */
    static List<String> tokenize(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        List<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        TokenCursor cursor = new TokenCursor();
        for (int index = 0; index < text.length(); index++) {
            char character = text.charAt(index);
            if (cursor.inQuote()) {
                cursor.accept(character, current);
            } else if (character == '\'' || character == '"') {
                cursor.open(character);
            } else if (Character.isWhitespace(character)) {
                cursor.flushIfStarted(tokens, current);
            } else {
                cursor.append(character, current);
            }
        }
        if (cursor.unclosed()) {
            throw new IllegalArgumentException("unclosed quote in launch arguments");
        }
        if (cursor.started()) {
            tokens.add(current.toString());
        }
        return List.copyOf(tokens);
    }

    /** Where the scanner sits: inside a quoted span or not, and whether the token under construction has content. */
    private static final class TokenCursor {

        private char quote = 0;
        private boolean started = false;

        boolean inQuote() {
            return quote != 0;
        }

        boolean unclosed() {
            return quote != 0;
        }

        boolean started() {
            return started;
        }

        void accept(char character, StringBuilder current) {
            if (character == quote) {
                quote = 0;
            } else {
                current.append(character);
            }
        }

        void open(char character) {
            quote = character;
            started = true;
        }

        void append(char character, StringBuilder current) {
            current.append(character);
            started = true;
        }

        void flushIfStarted(List<String> tokens, StringBuilder current) {
            if (!started) {
                return;
            }
            tokens.add(current.toString());
            current.setLength(0);
            started = false;
        }
    }
}
