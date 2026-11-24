package com.lightningpom.protocol;

import java.util.List;
import java.util.Map;

/**
 * A command to run on the agent. {@code argv} is an argument vector, never a shell string: the
 * agent must spawn the process directly so that characters such as {@code ;} or {@code $(...)} stay
 * literal arguments instead of reaching a shell interpreter.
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
        environment = environment == null ? Map.of() : Map.copyOf(environment);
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
    }
}
