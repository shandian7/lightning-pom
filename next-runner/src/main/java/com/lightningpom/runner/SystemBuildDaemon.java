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
import com.lightningpom.core.port.BuildDaemon;
import com.lightningpom.core.port.DockerBuildDaemon;
import com.lightningpom.protocol.BuildLogStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * The build daemon of decision 1B and 3A: the system git on the runner machine, credentials through temporary
 * helpers, and a workspace the build owns alone. The credential never touches the URL, an argument vector or a
 * log line; a refused credential is a failed build, not a prompt nobody answers. After the clone the daemon
 * reads {@code git rev-parse HEAD}, and an equal head ends the session as {@code UP_TO_DATE} without running.
 */
public final class SystemBuildDaemon implements BuildDaemon {

    private static final System.Logger LOG = System.getLogger("lightningpom.runner.build");

    private final Path buildRoot;

    /** Collected artifacts: a sibling of the workspace root, so a pull can never reach the cloned source. */
    private final Path artifactRoot;

    private final String gitCommand;

    /** Null on an agent-shaped process and on a runner whose engine did not answer; only container builds need it. */
    private final DockerBuildDaemon docker;

    private final DockerBuildCommands dockerBuilds;

    private final String svnCommand;
    private final boolean svnAvailable;
    private final BuildWorkspace workspace;
    private final SystemBuildRuns runs;

    public SystemBuildDaemon(Path buildRoot) {
        this(buildRoot, "git", null, "svn", false);
    }

    /** The git command is a seam so a witness can stand a fake git in front of the credential helpers. */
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
        this.dockerBuilds = new DockerBuildCommands(docker);
        this.svnCommand = svnCommand;
        this.svnAvailable = svnAvailable;
        this.workspace = new BuildWorkspace(this.buildRoot, this.artifactRoot);
        this.runs = new SystemBuildRuns(
                this.buildRoot,
                this.workspace,
                svnAvailable,
                this::requireGit,
                this::clone,
                this::head,
                this::checkoutSvn,
                this::checkedOutRevision,
                this::execute,
                dockerBuilds::build);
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
        return runs.run(job, output, cancelled);
    }

    /** The SVN sibling of {@link #run}: the same workspace and command, with the svn checkout instead of git. */
    @Override
    public BuildOutcome runSvn(SvnBuildJob job, Output output, BooleanSupplier cancelled) {
        return runs.runSvn(job, output, cancelled);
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
        SvnCommandRunner.authArguments(
                arguments,
                job.username(),
                job.password(),
                job.trustAnchor(),
                buildDir,
                helpers,
                BuildCredentials::writeTrustAnchor);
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
        SvnCommandRunner.run(
                arguments,
                buildDir,
                buildDir,
                job.privateKey(),
                helpers,
                job.password(),
                deadline,
                cancelled,
                "the control plane cancelled the checkout",
                "the deadline killed the checkout",
                "build-svn-checkout",
                SystemBuildDaemon::startSvn,
                (name, process, capture) ->
                        Thread.ofVirtual().name(name).start(() -> BuildDrains.svnCheckout(process, capture, output)),
                "svn checkout");
    }

    private static Process startSvn(
            List<String> arguments, Path workDir, Path helperDir, String privateKey, List<Path> helpers)
            throws IOException {
        ProcessBuilder builder = new ProcessBuilder(arguments);
        builder.directory(workDir.toFile());
        if (privateKey != null && !privateKey.isEmpty()) {
            Path identity = BuildCredentials.writeIdentity(helperDir, privateKey, helpers);
            builder.environment()
                    .put("SVN_SSH", "ssh -i " + BuildProcesses.shellQuote(identity) + " -o IdentitiesOnly=yes");
        }
        builder.redirectErrorStream(true);
        return builder.start();
    }

    /** The cron poll's read: one {@code svn info --show-item revision} against the polled URL. */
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
        SvnCommandRunner.authArguments(
                arguments,
                job.username(),
                job.password(),
                job.trustAnchor(),
                probeDir,
                helpers,
                BuildCredentials::writeTrustAnchor);
        if (!"HEAD".equals(job.effectiveRevision())) {
            arguments.add("--revision");
            arguments.add(job.effectiveRevision());
        }
        arguments.add(job.repositoryUrl());
        String answer = SvnCommandRunner.run(
                arguments,
                probeDir,
                probeDir,
                job.privateKey(),
                helpers,
                job.password(),
                deadline,
                null,
                null,
                "svn info did not answer before the deadline",
                "build-svn-info",
                SystemBuildDaemon::startSvn,
                (name, process, capture) ->
                        Thread.ofVirtual().name(name).start(() -> BuildDrains.svnInfo(process, capture)),
                "svn info");
        if (!answer.trim().matches("[0-9]{1,18}")) {
            throw new BuildFailedException("SVN_FAILED", "svn info answered no revision");
        }
        return answer.trim();
    }

    private String checkedOutRevision(Path source, Instant deadline, BooleanSupplier cancelled)
            throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder(svnCommand, "info", "--show-item", "revision", source.toString());
        builder.directory(source.toFile());
        builder.redirectErrorStream(true);
        CommandOutput output = BuildWait.runCommand(builder, deadline, cancelled);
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
        GitCloneEnv.apply(builder, job, buildDir, helpers);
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
        // The clone's own output is evidence too; git merges both pipes, and no credential appears in it.
        Thread drain =
                Thread.ofVirtual().name("build-clone-output").start(() -> BuildDrains.cloneOutput(clone, output));
        try {
            BuildWait.untilExit(
                    clone,
                    deadline,
                    cancelled,
                    "the control plane cancelled the clone",
                    "the deadline killed the clone");
        } finally {
            drain.interrupt();
            BuildProcesses.closePipes(clone);
        }
        if (clone.exitValue() != 0) {
            throw new BuildFailedException("GIT_FAILED", "git clone exited " + clone.exitValue());
        }
    }

    /** The commit the clone landed on; a value that is not an object name is a git failure. */
    private String head(Path source, Instant deadline, BooleanSupplier cancelled)
            throws IOException, InterruptedException {
        ProcessBuilder builder = new ProcessBuilder(gitCommand, "rev-parse", "HEAD");
        builder.directory(source.toFile());
        builder.redirectErrorStream(true);
        CommandOutput output = BuildWait.runCommand(builder, deadline, cancelled);
        if (output.exit() != 0) {
            throw new BuildFailedException("GIT_FAILED", "git rev-parse exited " + output.exit());
        }
        if (!output.text().matches("[0-9a-f]{40}|[0-9a-f]{64}")) {
            throw new BuildFailedException("GIT_FAILED", "git rev-parse answered no commit");
        }
        return output.text();
    }

    private int execute(String command, Path source, Output output, Instant deadline, BooleanSupplier cancelled)
            throws InterruptedException {
        ProcessBuilder builder = new ProcessBuilder("sh", "-c", command);
        builder.directory(source.toFile());
        Process process;
        try {
            process = builder.start();
        } catch (IOException e) {
            // The checkout is there and readable; the executor is what is missing.
            throw new BuildFailedException("RUNNER_ERROR", "the shell could not be started", e);
        }
        Thread out = BuildProcesses.pump(process.getInputStream(), BuildLogStream.STDOUT, output);
        Thread err = BuildProcesses.pump(process.getErrorStream(), BuildLogStream.STDERR, output);
        try {
            BuildWait.untilExit(
                    process,
                    deadline,
                    cancelled,
                    "the control plane cancelled the build",
                    "the deadline killed the build");
            return process.exitValue();
        } finally {
            out.interrupt();
            err.interrupt();
            BuildProcesses.closePipes(process);
        }
    }
}
