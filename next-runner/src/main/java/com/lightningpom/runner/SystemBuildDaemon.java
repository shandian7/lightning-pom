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
import com.lightningpom.core.build.BuildJob;
import com.lightningpom.core.build.BuildOutcome;
import com.lightningpom.core.build.SvnBuildJob;
import com.lightningpom.core.build.SvnInfoJob;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import com.lightningpom.core.port.BuildDaemon;
import com.lightningpom.core.port.DockerBuildDaemon;
import com.lightningpom.core.port.DockerUnavailableException;
import com.lightningpom.protocol.BuildLogStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * The build daemon of decision 1B and 3A: the system git on the runner machine, credentials through a
 * temporary helper, and a workspace the build owns alone.
 *
 * <p>The credential never touches the URL, an argument vector, or a log line. A password travels as two
 * environment variables read by a temporary askpass script whose own text holds no secret; a private key
 * travels as a temporary identity file offered to ssh with {@code IdentitiesOnly}. Both helpers live in the
 * build's own directory, are removed when the build ends whatever ended it, and the key file is created
 * owner-only where the filesystem supports it. The clone runs with {@code GIT_TERMINAL_PROMPT=0}: a refused
 * credential is a failed build, not a prompt nobody answers.
 *
 * <p>The workspace is {@code <root>/<configId>/<buildNo>/source}, cleared before every clone (decision in
 * the public API contract: reuse is a later configuration item). The command runs with that directory
 * as its working directory through {@code sh -c}, the same execution shape the script library's SHELL kind
 * uses; its two pipes stream back in write order until it exits, the deadline kills it, or the control
 * plane cancels it.
 *
 * <p>After the clone the daemon reads {@code git rev-parse HEAD}. That commit travels back with the outcome,
 * and when the job names the commit the last successful run built, an equal head ends the session as
 * {@code UP_TO_DATE} without running the command: the "build only new commits" rule is a comparison the
 * machine makes against what it actually checked out, not a second remote read on the control plane.
 *
 * <p>Host keys are accepted on first contact ({@code accept-new}): the runner has no known_hosts
 * infrastructure yet, and a build machine cloning from a forge it was told to clone from is the same
 * trust decision the asset probe makes once. Pinning per repository is a later slice's question.
 */
public final class SystemBuildDaemon implements BuildDaemon {

    private static final System.Logger LOG = System.getLogger("lightningpom.runner.build");

    private final Path buildRoot;

    /**
     * Where collected artifacts live. It is a sibling of the workspace root on purpose: the runner exposes
     * this tree as its one file root, so an operator pulling artifacts can never reach the cloned source.
     */
    private final Path artifactRoot;

    private final String gitCommand;

    /** Null on an agent-shaped process and on a runner whose engine did not answer; only container builds need it. */
    private final DockerBuildDaemon docker;

    private final String svnCommand;
    private final boolean svnAvailable;
    private final BuildWorkspace workspace;

    public SystemBuildDaemon(Path buildRoot) {
        this(buildRoot, "git", null, "svn", false);
    }

    /**
     * The git command is a seam so a witness can stand a fake git in front of the credential helpers and
     * read what they were offered; production always uses the system git on PATH.
     */
    SystemBuildDaemon(Path buildRoot, String gitCommand) {
        this(buildRoot, gitCommand, null, "svn", false);
    }

    /** The runner's shape: the same git and workspace, plus the engine a container build needs. */
    public SystemBuildDaemon(Path buildRoot, DockerBuildDaemon docker) {
        this(buildRoot, "git", docker, "svn", false);
    }

    /** The runner's full shape: the startup probe's svn answer is what makes build.svn an honest capability. */
    public SystemBuildDaemon(Path buildRoot, DockerBuildDaemon docker, String svnCommand, boolean svnAvailable) {
        this(buildRoot, "git", docker, svnCommand, svnAvailable);
    }

    /** The git/docker witness shape, kept for the tests that predate the svn seam. */
    SystemBuildDaemon(Path buildRoot, String gitCommand, DockerBuildDaemon docker) {
        this(buildRoot, gitCommand, docker, "svn", false);
    }

    SystemBuildDaemon(
            Path buildRoot, String gitCommand, DockerBuildDaemon docker, String svnCommand, boolean svnAvailable) {
        this.buildRoot = buildRoot.toAbsolutePath().normalize();
        this.artifactRoot = this.buildRoot.resolveSibling("artifacts");
        this.gitCommand = gitCommand;
        this.docker = docker;
        this.svnCommand = svnCommand;
        this.svnAvailable = svnAvailable;
        this.workspace = new BuildWorkspace(this.buildRoot, this.artifactRoot);
    }

    /** Whether this runner can answer a container build; the capability is advertised from this answer. */
    @Override
    public boolean supportsDocker() {
        return docker != null;
    }

    /** Whether the startup probe found a usable system svn client; the build.svn capability is this answer. */
    @Override
    public boolean supportsSvn() {
        return svnAvailable;
    }

    @Override
    public BuildOutcome run(BuildJob job, Output output, BooleanSupplier cancelled) {
        BuildJobValidation.requireWorkspaceNames(job);
        Instant deadline = Instant.now().plusMillis(job.timeoutMillis());
        Path buildDir = buildRoot.resolve(job.configId()).resolve(Long.toString(job.buildNo()));
        Path source = buildDir.resolve("source");
        List<Path> helpers = new ArrayList<>();
        String commitSha = null;
        try {
            workspace.pruneOldRuns(job.configId(), job.buildNo(), job.retentionDays(), Instant.now());
            BuildWorkspace.prepareWorkspace(buildDir, source);
            requireGit();
            BuildProcesses.checkCancelled(cancelled);
            clone(job, buildDir, source, helpers, deadline, cancelled, output);
            BuildProcesses.checkCancelled(cancelled);
            commitSha = head(source, deadline, cancelled);
            BuildProcesses.checkCancelled(cancelled);
            if (job.expectedCommit() != null && job.expectedCommit().equals(commitSha)) {
                // The transcript carries the reason nothing ran: an empty log beside UP_TO_DATE would leave
                // an operator guessing whether the build was skipped or silently lost.
                output.line(
                        BuildLogStream.STDOUT,
                        "Nothing to build: the branch head " + commitSha
                                + " is the commit the last successful run built\n");
                return BuildOutcome.upToDate(commitSha);
            }
            int exit = job.docker() == null
                    ? execute(job.command(), source, output, deadline, cancelled)
                    : dockerBuild(job, source, output, deadline, cancelled);
            if (exit == 0) {
                // A release reads this directory later; a failed build collects nothing, because half a
                // pipeline's output is not what the configuration promised.
                workspace.collectArtifacts(
                        job.configId(), job.buildNo(), job.artifactPaths(), source, output, deadline, cancelled);
            }
            return BuildOutcome.exited(exit, commitSha);
        } catch (BuildFailedException e) {
            // A failure after the clone names the commit it failed on; one during the clone has no commit to
            // name, and atCommit leaves it alone.
            throw e.atCommit(commitSha);
        } catch (IOException e) {
            throw new BuildFailedException("WORKSPACE_ERROR", "the workspace could not be prepared", e)
                    .atCommit(commitSha);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BuildFailedException("CANCELLED", "the build was interrupted", e).atCommit(commitSha);
        } finally {
            for (Path helper : helpers) {
                try {
                    Files.deleteIfExists(helper);
                } catch (IOException e) {
                    LOG.log(
                            System.Logger.Level.WARNING,
                            "could not remove a credential helper: "
                                    + e.getClass().getSimpleName());
                }
            }
        }
    }

    /**
     * The SVN sibling of {@link #run}: check out the row's URL at the requested revision, run the same shell
     * command, and collect the same artifacts. The credential reaches svn through its environment or stdin,
     * never through the argument vector; a configured trust anchor becomes the one certificate file the client
     * accepts, so an https server the system does not trust fails by default. The checkout's own output is the
     * operator's evidence, and a failure carries one of the three platform reasons the client's error code
     * names (credential, permission, reachability).
     *
     * <p>The revision is read back with {@code svn info --show-item revision} and logged, then compared with
     * the last successful run's revision: the same number means the command does not run.
     */
    @Override
    public BuildOutcome runSvn(SvnBuildJob job, Output output, BooleanSupplier cancelled) {
        if (!svnAvailable) {
            throw new BuildFailedException("SVN_UNAVAILABLE", "this runner has no usable system svn client");
        }
        BuildJobValidation.requireWorkspaceNames(job);
        Instant deadline = Instant.now().plusMillis(job.timeoutMillis());
        Path buildDir = buildRoot.resolve(job.configId()).resolve(Long.toString(job.buildNo()));
        Path source = buildDir.resolve("source");
        List<Path> helpers = new ArrayList<>();
        try {
            workspace.pruneOldRuns(job.configId(), job.buildNo(), job.retentionDays(), Instant.now());
            BuildWorkspace.prepareWorkspace(buildDir, source);
            BuildProcesses.checkCancelled(cancelled);
            checkoutSvn(job, buildDir, source, helpers, deadline, cancelled, output);
            BuildProcesses.checkCancelled(cancelled);
            String revision = checkedOutRevision(source, deadline, cancelled);
            output.line(BuildLogStream.STDOUT, "Checked out revision " + revision + "\n");
            if (job.expectedRevision() != null && job.expectedRevision().equals(revision)) {
                output.line(
                        BuildLogStream.STDOUT,
                        "Nothing to build: revision " + revision + " is the revision the last successful run built\n");
                return BuildOutcome.upToDate(null, revision);
            }
            int exit = execute(job.command(), source, output, deadline, cancelled);
            if (exit == 0) {
                workspace.collectArtifacts(
                        job.configId(), job.buildNo(), job.artifactPaths(), source, output, deadline, cancelled);
            }
            return BuildOutcome.exited(exit, null, revision);
        } catch (IOException e) {
            throw new BuildFailedException("WORKSPACE_ERROR", "the workspace could not be prepared", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BuildFailedException("CANCELLED", "the build was interrupted", e);
        } finally {
            for (Path helper : helpers) {
                try {
                    Files.deleteIfExists(helper);
                } catch (IOException e) {
                    LOG.log(
                            System.Logger.Level.WARNING,
                            "could not remove an svn credential helper: "
                                    + e.getClass().getSimpleName());
                }
            }
        }
    }

    private void checkoutSvn(
            SvnBuildJob job,
            Path buildDir,
            Path source,
            List<Path> helpers,
            Instant deadline,
            BooleanSupplier cancelled,
            Output output)
            throws IOException, InterruptedException {
        List<String> arguments = new ArrayList<>();
        arguments.add(svnCommand);
        arguments.add("checkout");
        addSvnAuth(arguments, job.username(), job.password(), job.trustAnchor(), buildDir, helpers);
        if (job.depth() != null && !"infinity".equals(job.depth())) {
            arguments.add("--depth");
            arguments.add(job.depth());
        }
        if (job.effectiveRevision() != null && !"HEAD".equals(job.effectiveRevision())) {
            arguments.add("--revision");
            arguments.add(job.effectiveRevision());
        }
        arguments.add(job.repositoryUrl());
        arguments.add(source.toString());
        Process process;
        try {
            process = startSvn(arguments, buildDir, buildDir, job.privateKey(), helpers);
        } catch (IOException e) {
            throw new BuildFailedException("SVN_UNAVAILABLE", "svn could not be started", e);
        }
        offerSvnPassword(process, job.password());
        BoundedCapture capture = new BoundedCapture();
        Thread drain = Thread.ofVirtual().name("build-svn-checkout").start(() -> {
            try (Reader reader = new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8)) {
                char[] buffer = new char[8_192];
                int read;
                while ((read = reader.read(buffer)) >= 0) {
                    if (read > 0) {
                        capture.append(buffer, 0, read);
                        output.line(BuildLogStream.STDOUT, new String(buffer, 0, read));
                    }
                }
            } catch (IOException bestEffortFailure) {
                // The process died mid-read; the exit code below is the answer.

                System.getLogger(SystemBuildDaemon.class.getName())
                        .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
            }
        });
        try {
            while (!process.waitFor(200, TimeUnit.MILLISECONDS)) {
                if (cancelled.getAsBoolean()) {
                    throw BuildProcesses.cancelled(process, "the control plane cancelled the checkout");
                }
                if (Instant.now().isAfter(deadline)) {
                    throw BuildProcesses.timedOut(process, "the deadline killed the checkout");
                }
            }
        } finally {
            BuildProcesses.awaitDrain(drain);
            BuildProcesses.closePipes(process);
        }
        if (process.exitValue() != 0) {
            throw svnFailure("svn checkout", process.exitValue(), capture.text());
        }
    }

    /**
     * The credential and certificate arguments every network svn command shares. The anchor is written to the
     * build's own directory and named through {@code ssl-authority-files}: a server the system does not trust
     * succeeds only because this row said so, and the file is removed with the build whatever ended it.
     */
    private static void addSvnAuth(
            List<String> arguments,
            String username,
            String password,
            String trustAnchor,
            Path helperDir,
            List<Path> helpers)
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
            Path anchor = writeTrustAnchor(helperDir, trustAnchor, helpers);
            arguments.add("--config-option");
            arguments.add("servers:global:ssl-authority-files=" + anchor);
        }
    }

    private static Process startSvn(
            List<String> arguments, Path workDir, Path helperDir, String privateKey, List<Path> helpers)
            throws IOException {
        ProcessBuilder builder = new ProcessBuilder(arguments);
        builder.directory(workDir.toFile());
        if (privateKey != null && !privateKey.isEmpty()) {
            Path identity = writeIdentity(helperDir, privateKey, helpers);
            builder.environment()
                    .put("SVN_SSH", "ssh -i " + BuildProcesses.shellQuote(identity) + " -o IdentitiesOnly=yes");
        }
        builder.redirectErrorStream(true);
        return builder.start();
    }

    /**
     * Offers the password on stdin, the one stream it is allowed to travel on. A client that exited before
     * reading it has its exit code as the answer; the failed write is not a second failure to report.
     */
    private static void offerSvnPassword(Process process, String password) {
        if (password == null || password.isEmpty()) {
            return;
        }
        try (OutputStream stdin = process.getOutputStream()) {
            stdin.write((password + "\n").getBytes(StandardCharsets.UTF_8));
            stdin.flush();
        } catch (IOException bestEffortFailure) {
            // The process closed its end first; the exit code below decides.

            System.getLogger(SystemBuildDaemon.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    private static BuildFailedException svnFailure(String what, int exitCode, String output) {
        String reason = SvnFailureClassifier.classify(output);
        return new BuildFailedException(reason == null ? "SVN_FAILED" : reason, what + " exited " + exitCode);
    }

    /**
     * The cron poll's read: one {@code svn info --show-item revision} against the URL, with the same
     * credential, identity file and trust anchor a checkout would use. No workspace, no command, no transcript;
     * the answer is the revision, or one of the three reasons the client's own output names.
     */
    @Override
    public String svnRevision(SvnInfoJob job) {
        if (!svnAvailable) {
            throw new BuildFailedException("SVN_UNAVAILABLE", "this runner has no usable system svn client");
        }
        Instant deadline = Instant.now().plusMillis(job.timeoutMillis());
        Path probeDir;
        try {
            Files.createDirectories(buildRoot);
            probeDir = Files.createTempDirectory(buildRoot, "svn-info-");
        } catch (IOException e) {
            throw new BuildFailedException("WORKSPACE_ERROR", "the svn poll workspace could not be prepared", e);
        }
        List<Path> helpers = new ArrayList<>();
        try {
            return querySvnInfo(job, probeDir, helpers, deadline);
        } catch (IOException e) {
            throw new BuildFailedException("WORKSPACE_ERROR", "the svn poll workspace could not be prepared", e);
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
            throw new BuildFailedException("CANCELLED", "interrupted while polling svn");
        } finally {
            for (Path helper : helpers) {
                try {
                    Files.deleteIfExists(helper);
                } catch (IOException e) {
                    LOG.log(
                            System.Logger.Level.WARNING,
                            "could not remove an svn poll helper: "
                                    + e.getClass().getSimpleName());
                }
            }
            try {
                BuildWorkspace.deleteTree(probeDir);
            } catch (IOException e) {
                LOG.log(
                        System.Logger.Level.WARNING,
                        "could not remove an svn poll directory: "
                                + e.getClass().getSimpleName());
            }
        }
    }

    /** Runs one bounded {@code svn info --show-item revision} against the polled URL and validates its answer. */
    private String querySvnInfo(SvnInfoJob job, Path probeDir, List<Path> helpers, Instant deadline)
            throws IOException, InterruptedException {
        List<String> arguments = new ArrayList<>();
        arguments.add(svnCommand);
        arguments.add("info");
        arguments.add("--show-item");
        arguments.add("revision");
        addSvnAuth(arguments, job.username(), job.password(), job.trustAnchor(), probeDir, helpers);
        if (!"HEAD".equals(job.effectiveRevision())) {
            arguments.add("--revision");
            arguments.add(job.effectiveRevision());
        }
        arguments.add(job.repositoryUrl());
        Process process;
        try {
            process = startSvn(arguments, probeDir, probeDir, job.privateKey(), helpers);
        } catch (IOException e) {
            throw new BuildFailedException("SVN_UNAVAILABLE", "svn could not be started", e);
        }
        offerSvnPassword(process, job.password());
        BoundedCapture capture = new BoundedCapture();
        Thread drain = Thread.ofVirtual().name("build-svn-info").start(() -> {
            try (Reader reader = new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8)) {
                char[] buffer = new char[8_192];
                int read;
                while ((read = reader.read(buffer)) >= 0) {
                    if (read > 0) {
                        capture.append(buffer, 0, read);
                    }
                }
            } catch (IOException bestEffortFailure) {
                // The process died mid-read; the exit code below is the answer.

                System.getLogger(SystemBuildDaemon.class.getName())
                        .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
            }
        });
        try {
            while (!process.waitFor(200, TimeUnit.MILLISECONDS)) {
                if (Instant.now().isAfter(deadline)) {
                    throw BuildProcesses.timedOut(process, "svn info did not answer before the deadline");
                }
            }
        } finally {
            BuildProcesses.awaitDrain(drain);
            BuildProcesses.closePipes(process);
        }
        if (process.exitValue() != 0) {
            throw svnFailure("svn info", process.exitValue(), capture.text());
        }
        String answer = capture.text().trim();
        if (!answer.matches("[0-9]{1,18}")) {
            throw new BuildFailedException("SVN_FAILED", "svn info answered no revision");
        }
        return answer;
    }

    private String checkedOutRevision(Path source, Instant deadline, BooleanSupplier cancelled)
            throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder(svnCommand, "info", "--show-item", "revision", source.toString());
        builder.directory(source.toFile());
        builder.redirectErrorStream(true);
        CommandOutput output = runCommand(builder, deadline, cancelled);
        if (output.exit() != 0 || !output.text().matches("[0-9]{1,18}")) {
            throw new BuildFailedException("SVN_FAILED", "svn did not answer a revision");
        }
        return output.text();
    }

    private void requireGit() {
        try {
            Process probe = new ProcessBuilder(gitCommand, "--version")
                    .redirectErrorStream(true)
                    .start();
            boolean finished = probe.waitFor(10, TimeUnit.SECONDS);
            if (!finished) {
                probe.destroyForcibly();
                throw new BuildFailedException("GIT_UNAVAILABLE", "git did not answer within ten seconds");
            }
            if (probe.exitValue() != 0) {
                throw new BuildFailedException("GIT_UNAVAILABLE", "git --version exited " + probe.exitValue());
            }
        } catch (IOException e) {
            throw new BuildFailedException("GIT_UNAVAILABLE", "this runner machine has no system git", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BuildFailedException("CANCELLED", "interrupted while probing git", e);
        }
    }

    private void clone(
            BuildJob job,
            Path buildDir,
            Path source,
            List<Path> helpers,
            Instant deadline,
            BooleanSupplier cancelled,
            Output output)
            throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder(
                gitCommand,
                "clone",
                "--branch",
                job.branch(),
                "--single-branch",
                job.repositoryUrl(),
                source.toString());
        builder.directory(buildDir.toFile());
        builder.environment().put("GIT_TERMINAL_PROMPT", "0");
        if (job.password() != null && !job.password().isEmpty()) {
            Path askpass = writeAskpass(buildDir, helpers);
            builder.environment().put("GIT_ASKPASS", askpass.toString());
            builder.environment().put("LIGHTNINGPOM_GIT_USERNAME", job.username());
            builder.environment().put("LIGHTNINGPOM_GIT_PASSWORD", job.password());
        } else if (job.privateKey() != null && !job.privateKey().isEmpty()) {
            Path identity = writeIdentity(buildDir, job.privateKey(), helpers);
            // GIT_SSH_COMMAND is one string the shell splits, so the identity path is quoted: a build root
            // under a directory with a space in it is a configuration an operator may legitimately choose,
            // and unquoted it would hand ssh a different file name.
            builder.environment()
                    .put(
                            "GIT_SSH_COMMAND",
                            "ssh -i " + BuildProcesses.shellQuote(identity)
                                    + " -o IdentitiesOnly=yes -o StrictHostKeyChecking=accept-new");
        }
        builder.redirectErrorStream(true);
        Process clone;
        try {
            clone = builder.start();
        } catch (IOException e) {
            // The probe above said git answers, so this is a start failure rather than a missing binary;
            // either way no clone happened, and "the workspace could not be prepared" would name the
            // wrong step.
            throw new BuildFailedException("GIT_FAILED", "git could not be started", e);
        }
        // The clone's own output is evidence too: a refused credential says so on stderr, and the operator
        // reads it in the transcript. Git merges the two pipes here, so it all travels as STDOUT. A credential
        // never appears in it: the URL carries none, and askpass answers over the environment, not the terminal.
        Thread drain = Thread.ofVirtual().name("build-clone-output").start(() -> {
            try (Reader reader = new InputStreamReader(clone.getInputStream(), StandardCharsets.UTF_8)) {
                char[] buffer = new char[8_192];
                int read;
                while ((read = reader.read(buffer)) >= 0) {
                    if (read > 0) {
                        output.line(BuildLogStream.STDOUT, new String(buffer, 0, read));
                    }
                }
            } catch (IOException bestEffortFailure) {
                // The clone died mid-read; its exit code below is the answer.

                System.getLogger(SystemBuildDaemon.class.getName())
                        .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
            }
        });
        try {
            while (!clone.waitFor(200, TimeUnit.MILLISECONDS)) {
                if (cancelled.getAsBoolean()) {
                    throw BuildProcesses.cancelled(clone, "the control plane cancelled the clone");
                }
                if (Instant.now().isAfter(deadline)) {
                    throw BuildProcesses.timedOut(clone, "the deadline killed the clone");
                }
            }
        } finally {
            drain.interrupt();
            BuildProcesses.closePipes(clone);
        }
        if (clone.exitValue() != 0) {
            throw new BuildFailedException("GIT_FAILED", "git clone exited " + clone.exitValue());
        }
    }

    /**
     * The commit the clone landed on: {@code git rev-parse HEAD} in the source directory. A repository that just
     * cloned always has a head, so a non-zero exit or a value that is not an object name is a git failure rather
     * than a build that continues without the fact its history is supposed to carry.
     */
    private String head(Path source, Instant deadline, BooleanSupplier cancelled)
            throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder(gitCommand, "rev-parse", "HEAD");
        builder.directory(source.toFile());
        builder.redirectErrorStream(true);
        CommandOutput output = runCommand(builder, deadline, cancelled);
        if (output.exit() != 0) {
            throw new BuildFailedException("GIT_FAILED", "git rev-parse exited " + output.exit());
        }
        if (!output.text().matches("[0-9a-f]{40}|[0-9a-f]{64}")) {
            throw new BuildFailedException("GIT_FAILED", "git rev-parse answered no commit");
        }
        return output.text();
    }

    /**
     * One short command whose whole answer is the point: it is waited for against the build's deadline and the
     * cancel flag, its merged output is returned, and its pipes are closed on every exit path. The two callers -
     * a revision lookup and a commit lookup - differ only in how they read the answer.
     */
    private CommandOutput runCommand(ProcessBuilder builder, Instant deadline, BooleanSupplier cancelled)
            throws IOException, InterruptedException {
        Process process = builder.start();
        try {
            while (!process.waitFor(200, TimeUnit.MILLISECONDS)) {
                if (cancelled.getAsBoolean()) {
                    throw BuildProcesses.cancelled(process, "the control plane cancelled the build");
                }
                if (Instant.now().isAfter(deadline)) {
                    throw BuildProcesses.timedOut(process, "the deadline killed the build");
                }
            }
            return new CommandOutput(
                    process.exitValue(),
                    new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim());
        } finally {
            BuildProcesses.closePipes(process);
        }
    }

    /**
     * The askpass script holds no secret: git calls it with the prompt, and it answers from the two
     * environment variables this process alone carries. The script is executable and removed with the build.
     */
    private static Path writeAskpass(Path buildDir, List<Path> helpers) throws IOException {
        Path script = Files.createTempFile(buildDir, "askpass-", ".sh");
        helpers.add(script);
        Files.writeString(script, """
                #!/bin/sh
                case "$1" in
                  *Username*) printf '%s' "$LIGHTNINGPOM_GIT_USERNAME" ;;
                  *) printf '%s' "$LIGHTNINGPOM_GIT_PASSWORD" ;;
                esac
                """, StandardCharsets.UTF_8);
        try {
            Files.setPosixFilePermissions(
                    script,
                    Set.of(
                            PosixFilePermission.OWNER_READ,
                            PosixFilePermission.OWNER_WRITE,
                            PosixFilePermission.OWNER_EXECUTE));
        } catch (UnsupportedOperationException bestEffortFailure) {
            // A filesystem without POSIX permissions still runs the script; the secret is in the environment.

            System.getLogger(SystemBuildDaemon.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
        return script;
    }

    /**
     * The row's PEM anchor as a file the client reads through {@code ssl-authority-files}. Public material, but
     * it lives beside the build and is removed with it, the same lifetime every other helper gets.
     */
    private static Path writeTrustAnchor(Path dir, String pem, List<Path> helpers) throws IOException {
        Path anchor = Files.createTempFile(dir, "trust-", ".pem");
        helpers.add(anchor);
        try {
            Files.setPosixFilePermissions(
                    anchor, Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        } catch (UnsupportedOperationException bestEffortFailure) {
            // Owner-only is the POSIX shape; elsewhere the file is still in the build's own directory.

            System.getLogger(SystemBuildDaemon.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
        Files.writeString(anchor, pem.endsWith("\n") ? pem : pem + "\n", StandardCharsets.UTF_8);
        return anchor;
    }

    private static Path writeIdentity(Path buildDir, String privateKey, List<Path> helpers) throws IOException {
        Path identity = Files.createTempFile(buildDir, "identity-", ".key");
        helpers.add(identity);
        try {
            Files.setPosixFilePermissions(
                    identity, Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        } catch (UnsupportedOperationException bestEffortFailure) {
            // Owner-only is the POSIX shape; elsewhere the file lives in the build's own directory and is
            // removed when the build ends.

            System.getLogger(SystemBuildDaemon.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
        Files.writeString(identity, privateKey.endsWith("\n") ? privateKey : privateKey + "\n", StandardCharsets.UTF_8);
        return identity;
    }

    /**
     * Runs one container build in the cloned workspace. The Dockerfile is a file the clone wrote, so a
     * configuration that names one the repository does not contain fails here rather than inside the engine's
     * error text: the operator reads a reason code, and the transcript stays the engine's own output.
     *
     * <p>Cancellation and the deadline are the engine callback's business - {@code buildImage} polls the same
     * flag and closes the stream, so a stopped build does not keep a daemon thread reading a socket.
     */
    private int dockerBuild(BuildJob job, Path source, Output output, Instant deadline, BooleanSupplier cancelled) {
        if (docker == null) {
            throw new BuildFailedException(
                    "DOCKER_UNAVAILABLE", "this runner has no docker engine to build an image with");
        }
        BuildJob.DockerBuild spec = job.docker();
        if (!Files.isRegularFile(source.resolve(spec.dockerfile()))) {
            throw new BuildFailedException("DOCKERFILE_MISSING", "the clone contains no " + spec.dockerfile());
        }
        long remaining = Math.max(1, Duration.between(Instant.now(), deadline).toMillis());
        try {
            String imageId = docker.buildImage(
                    source,
                    spec.dockerfile(),
                    spec.imageTag(),
                    remaining,
                    progress -> output.line(
                            BuildLogStream.STDOUT,
                            progress.status().endsWith("\n") ? progress.status() : progress.status() + "\n"),
                    cancelled);
            // The engine's own id is the one fact the tag does not carry, and the transcript is where an
            // operator looks when a tag is later moved: write it as a final line rather than inventing a frame.
            output.line(BuildLogStream.STDOUT, "Successfully built " + imageId + "\n");
            if (spec.pushRegistryHost() != null) {
                push(spec, output, deadline, cancelled);
            }
            return 0;
        } catch (DockerUnavailableException e) {
            if (cancelled.getAsBoolean()) {
                throw new BuildFailedException("CANCELLED", "the control plane cancelled the build", e);
            }
            throw new BuildFailedException("DOCKER_FAILED", "the docker engine did not finish the build", e);
        }
    }

    /**
     * The push half of a container build: the image the build just tagged is uploaded to the registry its tag
     * names, with the credential the control plane opened for that host. A push failure is its own reason -
     * "the image was built but not delivered" is a different fact from "the build failed", and the tag may
     * already be local when it happens.
     */
    private void push(BuildJob.DockerBuild spec, Output output, Instant deadline, BooleanSupplier cancelled) {
        long remaining = Math.max(1, Duration.between(Instant.now(), deadline).toMillis());
        try {
            docker.pushImage(
                    spec.imageTag(),
                    spec.pushRegistryHost(),
                    new DockerRegistryCredentials(spec.pushUsername(), spec.pushSecret()),
                    remaining,
                    progress -> output.line(
                            BuildLogStream.STDOUT,
                            progress.status().endsWith("\n") ? progress.status() : progress.status() + "\n"),
                    cancelled);
        } catch (DockerUnavailableException e) {
            if (cancelled.getAsBoolean()) {
                throw new BuildFailedException("CANCELLED", "the control plane cancelled the push", e);
            }
            throw new BuildFailedException("PUSH_FAILED", "the registry did not accept the image", e);
        }
    }

    private int execute(String command, Path source, Output output, Instant deadline, BooleanSupplier cancelled)
            throws InterruptedException {
        ProcessBuilder builder = new ProcessBuilder("sh", "-c", command);
        builder.directory(source.toFile());
        Process process;
        try {
            process = builder.start();
        } catch (IOException e) {
            // A machine without a shell is a runner problem, not a workspace one: the checkout is there
            // and readable, the executor is what is missing.
            throw new BuildFailedException("RUNNER_ERROR", "the shell could not be started", e);
        }
        Thread out = BuildProcesses.pump(process.getInputStream(), BuildLogStream.STDOUT, output);
        Thread err = BuildProcesses.pump(process.getErrorStream(), BuildLogStream.STDERR, output);
        try {
            while (!process.waitFor(200, TimeUnit.MILLISECONDS)) {
                if (cancelled.getAsBoolean()) {
                    throw BuildProcesses.cancelled(process, "the control plane cancelled the build");
                }
                if (Instant.now().isAfter(deadline)) {
                    throw BuildProcesses.timedOut(process, "the deadline killed the build");
                }
            }
            return process.exitValue();
        } finally {
            out.interrupt();
            err.interrupt();
            BuildProcesses.closePipes(process);
        }
    }
}
