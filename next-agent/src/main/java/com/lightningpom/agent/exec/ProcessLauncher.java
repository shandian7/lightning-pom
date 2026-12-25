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
package com.lightningpom.agent.exec;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
        Path privateTmp = privateTemporaryDirectory();
        ProcessBuilder builder = builder(argv, decision);
        Map<String, String> environment = new LinkedHashMap<>(decision.environment());
        environment.put("TMPDIR", privateTmp.toString());
        environment.put("TEMP", privateTmp.toString());
        environment.put("TMP", privateTmp.toString());
        ExecutionEnvironment.install(builder, environment);
        Process process;
        try {
            process = builder.start();
        } catch (IOException failed) {
            deleteTree(privateTmp);
            throw failed;
        }
        // The directory lives exactly as long as the process that owns it. A kill leaves it behind only when
        // the whole agent dies, which is the one case where nobody is left to clean up after it.
        process.onExit().thenRun(() -> deleteTree(privateTmp));
        policy.verifyStarted(process, decision.directory());
        return process;
    }

    /**
     * A directory only this command may write in. The baseline's {@code TMPDIR} is inherited from the agent's
     * own environment, which is shared with every other process the agent runs; a command that needs a scratch
     * file should not be able to see or replace another command's.
     */
    private static Path privateTemporaryDirectory() throws IOException {
        Path directory = Files.createTempDirectory("lightningpom-command-");
        try {
            Set<PosixFilePermission> ownerOnly =
                    EnumSet.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
            ownerOnly.add(PosixFilePermission.OWNER_EXECUTE);
            Files.setPosixFilePermissions(directory, ownerOnly);
        } catch (UnsupportedOperationException notPosix) {
            // The platform does not expose POSIX permissions; the process environment remains the boundary.

            System.getLogger(ProcessLauncher.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", notPosix);
        }
        return directory;
    }

    private static void deleteTree(Path root) {
        try (var paths = Files.walk(root)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // A scratch file a dead child still holds is the operating system's to reclaim.

                    System.getLogger(ProcessLauncher.class.getName())
                            .log(System.Logger.Level.WARNING, "best-effort operation failed", ignored);
                }
            });
        } catch (IOException ignored) {
            // Already gone, or the platform refuses to enumerate it; neither is a reason to fail the command.

            System.getLogger(ProcessLauncher.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", ignored);
        }
    }
}
