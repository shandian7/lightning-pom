package com.lightningpom.protocol;

import java.util.List;
import java.util.Map;

/**
 * A command to run on the agent. {@code argv} is an argument vector, never a shell string: the
 * agent must spawn the process directly so that characters such as {@code ;} or {@code $(...)} stay
 * literal arguments instead of reaching a shell interpreter.
 *
 * <p>The environment is checked by {@link EnvironmentPolicy}, the rulebook the service definition shares: a
 * legal name, a bounded size, and no name the platform keeps for itself. A command's environment is the
 * environment of the process it starts, so a name like {@code LD_PRELOAD} belongs in a refusal rather than in
 * a list of settings a peer is free to pick.
 */
public record CommandDispatch(
        String commandId,
        List<String> argv,
        String workingDirectory,
        long timeoutMillis,
        Map<String, String> environment) {

    public CommandDispatch {
        // Absent collections are "the peer predates the field", not a malformed frame; a missing argv is
        // still rejected below by the rule that names it, rather than by a NullPointerException here.
        argv = argv == null ? List.of() : List.copyOf(argv);
        if (commandId == null || commandId.isBlank()) {
            throw new IllegalArgumentException("commandId is required");
        }
        if (argv.isEmpty()) {
            throw new IllegalArgumentException("argv must contain at least the executable");
        }
        for (String argument : argv) {
            if (argument == null) {
                throw new IllegalArgumentException("argv must not contain null");
            }
            if (argument.indexOf('\0') >= 0) {
                throw new IllegalArgumentException("argv must not contain NUL");
            }
        }
        if (timeoutMillis <= 0) {
            throw new IllegalArgumentException("timeoutMillis must be positive");
        }
        // The environment is checked last and by the shared policy, so a command that carries an illegal
        // environment is refused by the same rulebook the service definition obeys. It used to carry nothing
        // at all: an argv vector was checked and the map beside it was trusted, which is how a name the
        // platform reserves reaches a process that was about to run it.
        environment = EnvironmentPolicy.checked(environment);
    }
}
