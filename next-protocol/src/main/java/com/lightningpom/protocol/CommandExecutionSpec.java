package com.lightningpom.protocol;

import java.util.List;
import java.util.Map;

/**
 * A command addressed to a directory the agent declared locally, in the V2 dispatch frame.
 *
 * <p>The old {@link CommandDispatch} carries an absolute working directory chosen by the sender, which a
 * control plane cannot judge: the meaning of a path exists only on the target machine. This record replaces
 * that path with a root id and a relative path, so the agent resolves both against its own {@code --execRoots}.
 * A peer can name a root; it cannot name where that root is, and it cannot climb out of it.
 *
 * <p>{@code argv} is still an argument vector, never a shell string, for the same reason as in the old frame.
 * {@code environment} passes the same {@link EnvironmentPolicy} check as every other environment the platform
 * sends, and the agent applies its own stricter, locally owned rules on top. {@code pathPrepend} is kept apart
 * from the environment because {@code PATH} is owned by the agent's baseline: a peer may put a vetted directory
 * in front of it, but may never replace it wholesale.
 *
 * <p>{@code policyId} names the rulebook the sender believed it was using. The agent records it in the result
 * so a later reader can tell which policy an execution ran under; it does not trust the value to widen anything.
 */
public record CommandExecutionSpec(
        String commandId,
        List<String> argv,
        String rootId,
        String relativePath,
        long timeoutMillis,
        Map<String, String> environment,
        List<String> pathPrepend,
        String policyId) {

    public static final String DEFAULT_POLICY_ID = "exec-policy/1";
    private static final int MAX_PATH_PREPEND_ENTRIES = 16;
    private static final int MAX_PATH_CHARS = 4096;

    public CommandExecutionSpec {
        argv = argv == null ? List.of() : List.copyOf(argv);
        environment = environment == null ? Map.of() : Map.copyOf(environment);
        pathPrepend = pathPrepend == null ? List.of() : List.copyOf(pathPrepend);
        if (commandId == null || commandId.isBlank()) {
            throw new IllegalArgumentException("commandId is required");
        }
        if (argv.isEmpty()) {
            throw new IllegalArgumentException("argv must contain at least the executable");
        }
        for (String argument : argv) {
            if (argument == null || argument.indexOf('\0') >= 0) {
                throw new IllegalArgumentException("argv must contain neither null nor NUL");
            }
        }
        if (rootId == null || rootId.isBlank()) {
            throw new IllegalArgumentException("rootId is required; a V2 command is addressed to a declared root");
        }
        if (timeoutMillis <= 0) {
            throw new IllegalArgumentException("timeoutMillis must be positive");
        }
        environment = EnvironmentPolicy.checked(environment);
        if (pathPrepend.size() > MAX_PATH_PREPEND_ENTRIES) {
            throw new IllegalArgumentException(
                    "pathPrepend must have at most " + MAX_PATH_PREPEND_ENTRIES + " entries");
        }
        for (String entry : pathPrepend) {
            if (entry == null || entry.isBlank() || entry.length() > MAX_PATH_CHARS || entry.indexOf('\0') >= 0) {
                throw new IllegalArgumentException("each pathPrepend entry must be a bounded, non-blank path");
            }
        }
        policyId = policyId == null || policyId.isBlank() ? DEFAULT_POLICY_ID : policyId.trim();
    }
}
