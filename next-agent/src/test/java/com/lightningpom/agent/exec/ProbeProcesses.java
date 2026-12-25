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

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

/**
 * Child process used by CommandRunnerTest. It writes what it received rather than what it echoes,
 * because CommandResult deliberately carries digests instead of output, so an argv-fidelity
 * assertion needs a side channel the test can read back verbatim.
 *
 * <p>Modes: {@code dump <file> <args...>} writes each remaining argument on its own line;
 * {@code sleep <millis>} blocks; {@code spam <count>} writes that many 'x' bytes to stdout;
 * {@code env <file> <NAME>} writes the value of that environment variable to the file;
 * {@code sleep-pid <millis> <pidfile>} writes its own pid to the file and then blocks;
 * {@code leave-holder <millis> <pidfile>} spawns a {@code sleep-pid} child that inherits this process's
 * stdout and exits, leaving the pipe's write end held by a process the runner never started;
 * {@code spawn-and-sleep <millis> <pidfile>} does the same and then blocks, so the holder is a live
 * descendant of the command when its timeout fires.
 */
public final class ProbeProcesses {

    private ProbeProcesses() {}

    public static void main(String[] args) throws IOException, InterruptedException {
        if (args.length == 0) {
            return;
        }
        switch (args[0]) {
            case "dump" -> {
                Path file = Path.of(args[1]);
                StringBuilder sb = new StringBuilder();
                for (int i = 2; i < args.length; i++) {
                    sb.append("ARG=[").append(args[i]).append("]").append(System.lineSeparator());
                }
                Files.writeString(file, sb.toString(), StandardCharsets.UTF_8);
            }
            case "sleep" -> {
                System.out.flush();
                Thread.sleep(Long.parseLong(args[1]));
            }
            case "sleep-pid" -> {
                System.out.flush();
                Files.writeString(
                        Path.of(args[2]), String.valueOf(ProcessHandle.current().pid()));
                Thread.sleep(Long.parseLong(args[1]));
            }
            case "leave-holder" -> {
                // A real output byte before the holder is planted: the join deadline then expires with
                // bytes already captured and no EOF in sight, which is exactly the shape the result's
                // outputIncomplete flag exists to name.
                System.out.print("held");
                System.out.flush();
                spawnHolder(args);
            }
            case "spawn-and-sleep" -> {
                System.out.flush();
                spawnHolder(args);
                Thread.sleep(Long.parseLong(args[1]));
            }
            case "spam" -> {
                byte[] block = new byte[512];
                Arrays.fill(block, (byte) 'x');
                try (OutputStream out = new FileOutputStream(FileDescriptor.out)) {
                    int remaining = Integer.parseInt(args[1]);
                    while (remaining > 0) {
                        int chunk = Math.min(block.length, remaining);
                        out.write(block, 0, chunk);
                        remaining -= chunk;
                    }
                    out.flush();
                }
            }
            case "output" -> {
                System.out.print("out-你好");
                System.out.flush();
                System.err.print("err-✓");
                System.err.flush();
            }
            case "env" ->
                Files.writeString(Path.of(args[1]), String.valueOf(System.getenv(args[2])), StandardCharsets.UTF_8);
            // Fail loudly, and with a non-zero exit: a mode this child does not know is a bug in the
            // caller's argv, and printing "unexpected mode" as if the child had succeeded would hand
            // that bug a clean exit code and a test failure pointing anywhere but here.
            default -> throw new IllegalArgumentException("unexpected mode " + List.of(args));
        }
    }

    /**
     * Spawns a {@code sleep-pid} child that inherits this process's io. {@code inheritIO} is the whole
     * point: the holder keeps the parent's stdout (the runner's pipe) open, whether the parent then exits
     * ({@code leave-holder}) or stays alive past its own timeout ({@code spawn-and-sleep}).
     */
    private static void spawnHolder(String[] args) throws IOException {
        String command = ProcessHandle.current().info().command().orElseThrow();
        new ProcessBuilder(
                        command,
                        "-cp",
                        System.getProperty("java.class.path"),
                        ProbeProcesses.class.getName(),
                        "sleep-pid",
                        args[1],
                        args[2])
                .inheritIO()
                .start();
    }
}
