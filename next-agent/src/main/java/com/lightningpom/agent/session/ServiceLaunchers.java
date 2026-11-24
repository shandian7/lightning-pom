package com.lightningpom.agent.session;

import com.lightningpom.protocol.ServiceDefinitionPayload;
import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Turns a service definition into the argv that starts its process (M14-2). The three run modes are three real
 * launchers, not one shell command wearing a label:
 *
 * <ul>
 *   <li>{@code JAR} runs the agent's own JVM binary with {@code -cp <workingDirectory>/*:<workingDirectory>} and
 *       the definition's {@code mainClass}; the working directory is the per-service lib directory, so its jars
 *       and loose classes are the classpath. {@code jvmArgs} and {@code args} are tokenized into an argv vector,
 *       never handed to a shell.
 *   <li>{@code FILE} runs {@code sh -c <command>} — an arbitrary executable command line.
 *   <li>{@code SCRIPT} runs {@code sh -c <command>} where {@code command} is the script body the control plane
 *       rendered from the script library before sending (the same {@code sh -c} shape M3 dispatch uses).
 * </ul>
 *
 * <p>Output is not discarded here any more (M14-4): {@link AgentServiceWorker} opens the service's log sink
 * and pumps both streams into it, because a {@code redirectOutput(file)} cannot rotate a file the child still
 * holds open. {@code runAsUser} is refused by omission — the child runs as the agent's own user, and a root
 * agent is refused here (M14 decision Q13) rather than silently launching root children.
 */
final class ServiceLaunchers {

    private ServiceLaunchers() {}

    static ProcessBuilder builder(ServiceDefinitionPayload definition) {
        requireNonRoot();
        ProcessBuilder builder = new ProcessBuilder(argv(definition));
        builder.directory(Path.of(definition.workingDirectory()).toFile());
        builder.environment().putAll(definition.environment());
        return builder;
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
        String os = System.getProperty("os.name", "");
        if (os.toLowerCase(Locale.ROOT).contains("windows")) {
            return;
        }
        if ("root".equals(System.getProperty("user.name"))) {
            throw new IllegalStateException(
                    "the agent runs as root; services refuse to launch (run the agent as a non-root user)");
        }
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
        char quote = 0;
        boolean started = false;
        for (int index = 0; index < text.length(); index++) {
            char character = text.charAt(index);
            if (quote != 0) {
                if (character == quote) {
                    quote = 0;
                } else {
                    current.append(character);
                }
            } else if (character == '\'' || character == '"') {
                quote = character;
                started = true;
            } else if (Character.isWhitespace(character)) {
                if (started) {
                    tokens.add(current.toString());
                    current.setLength(0);
                    started = false;
                }
            } else {
                current.append(character);
                started = true;
            }
        }
        if (quote != 0) {
            throw new IllegalArgumentException("unclosed quote in launch arguments");
        }
        if (started) {
            tokens.add(current.toString());
        }
        return List.copyOf(tokens);
    }
}
