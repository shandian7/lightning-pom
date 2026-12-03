package com.lightningpom.agent.exec;

import java.io.IOException;
import java.util.List;

/**
 * The one place in the agent that builds a process.
 *
 * <p>Both execution faces - a dispatched command and a managed service - end in a child process whose working
 * directory and environment come from {@link ExecutionPolicy}. Keeping the {@code ProcessBuilder} construction
 * here rather than at each caller is what makes the policy a boundary instead of advice: a caller cannot set a
 * directory the policy did not resolve, because it never touches the builder's directory. The architecture test
 * refuses a {@code new ProcessBuilder} anywhere else in the agent, with the self-upgrade helper as the one
 * documented exemption (it launches a locally verified binary and accepts no peer input).
 *
 * <p>{@link #start} also performs the after-start check, because the window between resolving a directory and
 * the child using it is the one the policy can only detect, never prevent. A caller that started the process
 * itself could forget that check; here it cannot.
 */
public final class ProcessLauncher {

    private ProcessLauncher() {}

    /**
     * A builder configured from the policy's decision: the resolved directory (null means the agent's own) and
     * the assembled environment, never an inherited one.
     */
    public static ProcessBuilder builder(List<String> argv, ExecutionPolicy.Decision decision) {
        ProcessBuilder builder = new ProcessBuilder(argv);
        if (decision.directory() != null) {
            builder.directory(decision.directory().toFile());
        }
        ExecutionEnvironment.install(builder, decision.environment());
        return builder;
    }

    /**
     * Starts the child and verifies it is still where the policy put it. The refusal this can throw is a
     * terminal answer: the process is killed before the exception leaves.
     */
    public static Process start(List<String> argv, ExecutionPolicy.Decision decision, ExecutionPolicy policy)
            throws IOException {
        Process process = builder(argv, decision).start();
        policy.verifyStarted(process, decision.directory());
        return process;
    }
}
