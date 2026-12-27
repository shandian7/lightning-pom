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
import com.lightningpom.core.port.BuildDaemon.Output;
import com.lightningpom.protocol.BuildLogStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * The two run orchestrations: prepare the workspace, clone or check out, read the landed commit/revision, apply
 * the up-to-date comparison, run the shell or container command, and collect artifacts on success.
 *
 * <p>The steps that own child processes are supplied by the daemon, which keeps the OS resource acquisitions in
 * one place; this class only sequences them and maps their failures onto the platform reason codes.
 */
final class SystemBuildRuns {

    @FunctionalInterface
    interface VcsProbe {
        void requireVcs();
    }

    @FunctionalInterface
    interface Cloner {
        void clone(
                BuildJob job,
                Path buildDir,
                Path source,
                List<Path> helpers,
                Instant deadline,
                BooleanSupplier cancelled,
                Output output)
                throws IOException, InterruptedException;
    }

    @FunctionalInterface
    interface HeadReader {
        String head(Path source, Instant deadline, BooleanSupplier cancelled) throws IOException, InterruptedException;
    }

    @FunctionalInterface
    interface SvnCheckout {
        void checkout(
                SvnBuildJob job,
                Path buildDir,
                Path source,
                List<Path> helpers,
                Instant deadline,
                BooleanSupplier cancelled,
                Output output)
                throws IOException, InterruptedException;
    }

    @FunctionalInterface
    interface RevisionReader {
        String revision(Path source, Instant deadline, BooleanSupplier cancelled)
                throws IOException, InterruptedException;
    }

    @FunctionalInterface
    interface CommandRunner {
        int execute(String command, Path source, Output output, Instant deadline, BooleanSupplier cancelled)
                throws InterruptedException;
    }

    @FunctionalInterface
    interface DockerBuilder {
        int build(BuildJob job, Path source, Output output, Instant deadline, BooleanSupplier cancelled);
    }

    private final Path buildRoot;
    private final BuildWorkspace workspace;
    private final boolean svnAvailable;
    private final VcsProbe vcsProbe;
    private final Cloner cloner;
    private final HeadReader headReader;
    private final SvnCheckout svnCheckout;
    private final RevisionReader revisionReader;
    private final CommandRunner commandRunner;
    private final DockerBuilder dockerBuilder;

    @SuppressWarnings("PMD.ExcessiveParameterList")
    SystemBuildRuns(
            Path buildRoot,
            BuildWorkspace workspace,
            boolean svnAvailable,
            VcsProbe vcsProbe,
            Cloner cloner,
            HeadReader headReader,
            SvnCheckout svnCheckout,
            RevisionReader revisionReader,
            CommandRunner commandRunner,
            DockerBuilder dockerBuilder) {
        this.buildRoot = buildRoot;
        this.workspace = workspace;
        this.svnAvailable = svnAvailable;
        this.vcsProbe = vcsProbe;
        this.cloner = cloner;
        this.headReader = headReader;
        this.svnCheckout = svnCheckout;
        this.revisionReader = revisionReader;
        this.commandRunner = commandRunner;
        this.dockerBuilder = dockerBuilder;
    }

    BuildOutcome run(BuildJob job, Output output, BooleanSupplier cancelled) {
        BuildJobValidation.requireWorkspaceNames(job);
        Instant deadline = Instant.now().plusMillis(job.timeoutMillis());
        Path buildDir = buildRoot.resolve(job.configId()).resolve(Long.toString(job.buildNo()));
        Path source = buildDir.resolve("source");
        List<Path> helpers = new ArrayList<>();
        String commitSha = null;
        try {
            workspace.pruneOldRuns(job.configId(), job.buildNo(), job.retentionDays(), Instant.now());
            BuildWorkspace.prepareWorkspace(buildDir, source);
            vcsProbe.requireVcs();
            BuildProcesses.checkCancelled(cancelled);
            cloner.clone(job, buildDir, source, helpers, deadline, cancelled, output);
            BuildProcesses.checkCancelled(cancelled);
            commitSha = headReader.head(source, deadline, cancelled);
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
                    ? commandRunner.execute(job.command(), source, output, deadline, cancelled)
                    : dockerBuilder.build(job, source, output, deadline, cancelled);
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
            deleteHelpers(helpers, "a credential helper: ");
        }
    }

    BuildOutcome runSvn(SvnBuildJob job, Output output, BooleanSupplier cancelled) {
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
            svnCheckout.checkout(job, buildDir, source, helpers, deadline, cancelled, output);
            BuildProcesses.checkCancelled(cancelled);
            String revision = revisionReader.revision(source, deadline, cancelled);
            output.line(BuildLogStream.STDOUT, "Checked out revision " + revision + "\n");
            if (job.expectedRevision() != null && job.expectedRevision().equals(revision)) {
                output.line(
                        BuildLogStream.STDOUT,
                        "Nothing to build: revision " + revision + " is the revision the last successful run built\n");
                return BuildOutcome.upToDate(null, revision);
            }
            int exit = commandRunner.execute(job.command(), source, output, deadline, cancelled);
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
            deleteHelpers(helpers, "an svn credential helper: ");
        }
    }

    private static void deleteHelpers(List<Path> helpers, String label) {
        for (Path helper : helpers) {
            try {
                Files.deleteIfExists(helper);
            } catch (IOException e) {
                System.getLogger(SystemBuildDaemon.class.getName())
                        .log(
                                System.Logger.Level.WARNING,
                                "could not remove " + label + e.getClass().getSimpleName());
            }
        }
    }
}
