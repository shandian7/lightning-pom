package com.lightningpom.agent.exec;

import java.util.Locale;

/**
 * The account the agent runs as.
 *
 * <p>An agent that runs as root turns every allowed command into root code execution, and the command channel
 * has no sandbox that would make that acceptable. The refusal lives here rather than in one caller so the
 * command face, the service face and anything else that creates a process share the same answer.
 */
public final class ExecUser {

    private ExecUser() {}

    /** Refuses to continue on a POSIX machine when this JVM runs as root. Windows has no equivalent here. */
    public static void requireNonRoot() {
        String os = System.getProperty("os.name", "");
        if (os.toLowerCase(Locale.ROOT).contains("windows")) {
            return;
        }
        if ("root".equals(System.getProperty("user.name"))) {
            throw new IllegalStateException(
                    "the agent runs as root; command execution and service launch refuse to start"
                            + " (run the agent as a non-root user)");
        }
    }
}
