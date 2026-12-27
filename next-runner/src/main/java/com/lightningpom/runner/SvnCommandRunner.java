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
package com.lightningpom.runner;

import com.lightningpom.core.build.BuildFailedException;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * The shared svn subprocess shape: credential arguments, the stdin password, a bounded tail of merged output,
 * and the wait/reap every checkout and poll performs. The command line itself is built by the caller because a
 * checkout names a URL and a revision while a poll names only the URL.
 */
final class SvnCommandRunner {

    private static final System.Logger LOG = System.getLogger(SystemBuildDaemon.class.getName());

    private SvnCommandRunner() {}

    interface ProcessOpen {
        Process open(List<String> arguments, Path workDir, Path helperDir, String privateKey, List<Path> helpers)
                throws IOException;
    }

    interface DrainOpen {
        Thread open(String name, Process process, BoundedCapture capture);
    }

    interface TrustAnchorWriter {
        Path write(Path dir, String pem, List<Path> helpers) throws IOException;
    }

    /**
     * The credential and certificate arguments every network svn command shares. The anchor is written to the
     * build's own directory and named through {@code ssl-authority-files}: a server the system does not trust
     * succeeds only because this row said so, and the file is removed with the build whatever ended it.
     */
    static void authArguments(
            List<String> arguments,
            String username,
            String password,
            String trustAnchor,
            Path helperDir,
            List<Path> helpers,
            TrustAnchorWriter writer)
            throws IOException {
        arguments.add("--non-interactive");
        if (username != null && !username.isBlank()) {
            arguments.add("--username");
            arguments.add(username);
        }
        if (password != null && !password.isEmpty()) {
            arguments.add("--password-from-stdin");
        }
        if (trustAnchor != null && !trustAnchor.isBlank()) {
            Path anchor = writer.write(helperDir, trustAnchor, helpers);
            arguments.add("--config-option");
            arguments.add("servers:global:ssl-authority-files=" + anchor);
        }
    }

    /**
     * Offers the password on stdin, the one stream it is allowed to travel on. A client that exited before
     * reading it has its exit code as the answer; the failed write is not a second failure to report.
     */
    static void offerPassword(Process process, String password) {
        if (password == null || password.isEmpty()) {
            return;
        }
        try (OutputStream stdin = process.getOutputStream()) {
            stdin.write((password + "\n").getBytes(StandardCharsets.UTF_8));
            stdin.flush();
        } catch (IOException bestEffortFailure) {
            // The process closed its end first; the exit code below decides.

            LOG.log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    static BuildFailedException failure(String what, int exitCode, String output) {
        String reason = SvnFailureClassifier.classify(output);
        return new BuildFailedException(reason == null ? "SVN_FAILED" : reason, what + " exited " + exitCode);
    }

    /** Starts one svn child, streams its output into the transcript/tail, waits out the deadline, and reaps it. */
    @SuppressWarnings("PMD.ExcessiveParameterList")
    static String run(
            List<String> arguments,
            Path workDir,
            Path helperDir,
            String privateKey,
            List<Path> helpers,
            String password,
            Instant deadline,
            BooleanSupplier cancelled,
            String cancelMessage,
            String timeoutMessage,
            String drainName,
            ProcessOpen opener,
            DrainOpen drainer,
            String what)
            throws IOException, InterruptedException {
        Process process;
        try {
            process = opener.open(arguments, workDir, helperDir, privateKey, helpers);
        } catch (IOException e) {
            throw new BuildFailedException("SVN_UNAVAILABLE", "svn could not be started", e);
        }
        offerPassword(process, password);
        BoundedCapture capture = new BoundedCapture();
        Thread drain = drainer.open(drainName, process, capture);
        try {
            BuildWait.untilExit(process, deadline, cancelled, cancelMessage, timeoutMessage);
        } finally {
            BuildProcesses.awaitDrain(drain);
            BuildProcesses.closePipes(process);
        }
        if (process.exitValue() != 0) {
            throw failure(what, process.exitValue(), capture.text());
        }
        return capture.text();
    }
}
