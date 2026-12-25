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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.build.BuildArtifacts;
import com.lightningpom.core.build.BuildFailedException;
import com.lightningpom.core.build.BuildJob;
import com.lightningpom.core.build.BuildOutcome;
import com.lightningpom.core.build.SvnBuildJob;
import com.lightningpom.core.build.SvnInfoJob;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import com.lightningpom.core.port.BuildDaemon.Output;
import com.lightningpom.core.port.DockerBuildDaemon;
import com.lightningpom.core.port.DockerDaemon.Progress;
import com.lightningpom.core.port.DockerUnavailableException;
import com.lightningpom.protocol.BuildLogStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The build daemon against a real system git and a real shell: the clone lands in a cleared workspace, the
 * command's two pipes stream back, and the credential helpers are offered to git without ever touching the
 * URL, an argument, or a file that outlives the build.
 *
 * <p>The repository is a local one this suite commits itself - the clone path is the production path, only
 * the transport is loopback. The credential witnesses stand a fake git in front of the helpers through the
 * package seam and read what it was offered; a real forge is not required to prove the secret never leaks.
 */
class SystemBuildDaemonTest {

    @TempDir
    Path temp;

    private Path buildRoot() {
        return temp.resolve("build");
    }

    /** Commits one file into a fresh local repository and returns its path. */
    private Path repository(String branch) throws Exception {
        Path repo = Files.createDirectories(temp.resolve("repo-" + UUID.randomUUID()));
        run(repo, "git", "init", "-q", "-b", branch);
        run(repo, "git", "config", "user.email", "witness@example.com");
        run(repo, "git", "config", "user.name", "witness");
        Files.writeString(repo.resolve("file.txt"), "content\n");
        run(repo, "git", "add", "file.txt");
        run(repo, "git", "commit", "-q", "-m", "one");
        return repo;
    }

    /** The same repository with a Dockerfile the container build can read. */
    private Path repositoryWithDockerfile(String branch) throws Exception {
        Path repo = repository(branch);
        Files.writeString(repo.resolve("Dockerfile"), "FROM alpine\n");
        run(repo, "git", "add", "Dockerfile");
        run(repo, "git", "commit", "-q", "-m", "dockerfile");
        return repo;
    }

    private static BuildJob pushingJob(Path repo, String branch, String dockerfile, String tag) {
        return new BuildJob(
                UUID.randomUUID().toString(),
                1,
                repo.toString(),
                branch,
                null,
                null,
                null,
                null,
                new BuildJob.DockerBuild(dockerfile, tag, "registry.example.com", "robot", "push-token"),
                60_000);
    }

    private static BuildJob dockerJob(Path repo, String branch, String dockerfile, String tag) {
        return new BuildJob(
                UUID.randomUUID().toString(),
                1,
                repo.toString(),
                branch,
                null,
                null,
                null,
                null,
                new BuildJob.DockerBuild(dockerfile, tag),
                60_000);
    }

    private static void run(Path dir, String... command) throws Exception {
        Process process = new ProcessBuilder(command)
                .directory(dir.toFile())
                .redirectErrorStream(true)
                .start();
        assertTrue(process.waitFor(30, TimeUnit.SECONDS), "git helper did not finish");
        assertEquals(
                0,
                process.exitValue(),
                "git helper failed: " + new String(process.getInputStream().readAllBytes()));
    }

    private static BuildJob job(Path repo, String branch, String command, long timeoutMillis) {
        return new BuildJob(
                UUID.randomUUID().toString(), 1, repo.toString(), branch, null, null, null, command, timeoutMillis);
    }

    private static BuildJob job(Path repo, String branch, String command, long timeoutMillis, String expectedCommit) {
        return new BuildJob(
                UUID.randomUUID().toString(),
                1,
                repo.toString(),
                branch,
                null,
                null,
                null,
                command,
                timeoutMillis,
                expectedCommit);
    }

    /** The repository's own head: what the daemon's rev-parse must answer. */
    private static String head(Path repo) throws Exception {
        Process process = new ProcessBuilder("git", "rev-parse", "HEAD")
                .directory(repo.toFile())
                .redirectErrorStream(true)
                .start();
        assertTrue(process.waitFor(30, TimeUnit.SECONDS), "git rev-parse did not finish");
        return new String(process.getInputStream().readAllBytes()).trim();
    }

    private static BuildJob artifactJob(
            Path repo, String branch, String command, List<String> artifacts, int retentionDays) {
        return new BuildJob(
                UUID.randomUUID().toString(),
                1,
                repo.toString(),
                branch,
                null,
                null,
                null,
                command,
                60_000,
                null,
                artifacts,
                retentionDays);
    }

    private static final class Recorder implements Output {
        private final List<String> lines = new ArrayList<>();

        @Override
        public void line(BuildLogStream stream, String text) {
            synchronized (lines) {
                lines.add(stream + ":" + text);
            }
        }

        private String joined() {
            synchronized (lines) {
                return String.join("", lines);
            }
        }
    }

    @Test
    void anSvnBuildChecksOutAtTheRevisionAndNeverPutsThePasswordInArgv() throws Exception {
        Path fakeDir = Files.createDirectories(temp.resolve("fake-svn"));
        Path fakeSvn = fakeDir.resolve("svn");
        Files.writeString(fakeSvn, """
                #!/bin/sh
                if [ "$1" = "checkout" ]; then
                  for last in "$@"; do :; done
                  mkdir -p "$last"
                  printf '%s\n' "$@" > argv.txt
                  cat > password.txt
                  exit 0
                fi
                if [ "$1" = "info" ]; then
                  printf '42\n'
                  exit 0
                fi
                exit 9
                """);
        assertTrue(fakeSvn.toFile().setExecutable(true));
        SystemBuildDaemon daemon = new SystemBuildDaemon(buildRoot(), "git", null, fakeSvn.toString(), true);
        Recorder output = new Recorder();
        String configId = UUID.randomUUID().toString();
        SvnBuildJob job = new SvnBuildJob(
                configId,
                1,
                "svn://svn.example.com/acme/trunk",
                "42",
                "svn-ops",
                "s3cret",
                null,
                "printf built > built.txt",
                60_000,
                null,
                List.of("built.txt"),
                0);

        BuildOutcome outcome = daemon.runSvn(job, output, () -> false);

        assertEquals(0, outcome.exitCode());
        assertNull(outcome.commitSha());
        assertTrue(output.joined().contains("Checked out revision 42"), output.joined());
        Path buildDir = buildRoot().resolve(configId).resolve("1");
        assertTrue(Files.exists(buildDir.resolve("source/built.txt")));
        String argv = Files.readString(buildDir.resolve("argv.txt"));
        assertFalse(argv.contains("s3cret"), "the password must not reach svn's argument vector");
        assertEquals("s3cret\n", Files.readString(buildDir.resolve("password.txt")));
        assertTrue(Files.exists(
                temp.resolve("artifacts").resolve(configId).resolve("1").resolve(BuildArtifacts.MANIFEST_NAME)));
    }

    /**
     * The depth a job carries is a narrowing instruction, and the client's default is already infinity -
     * so the daemon forwards {@code empty}, {@code files} and {@code immediates} and stays silent on
     * {@code infinity}. Both halves are asserted because a daemon that always forwarded the flag would
     * look identical on a narrowing job, and would send a redundant option on every ordinary checkout.
     */
    @Test
    void anSvnCheckoutSendsTheDepthOnlyWhenItNarrowsTheTree() throws Exception {
        Path fakeDir = Files.createDirectories(temp.resolve("fake-svn-depth"));
        Path fakeSvn = fakeDir.resolve("svn");
        Files.writeString(fakeSvn, """
                #!/bin/sh
                if [ "$1" = "checkout" ]; then
                  for last in "$@"; do :; done
                  mkdir -p "$last"
                  printf '%s\n' "$@" > argv.txt
                  exit 0
                fi
                if [ "$1" = "info" ]; then
                  printf '42\n'
                  exit 0
                fi
                exit 9
                """);
        assertTrue(fakeSvn.toFile().setExecutable(true));
        SystemBuildDaemon daemon = new SystemBuildDaemon(buildRoot(), "git", null, fakeSvn.toString(), true);

        String narrowed = UUID.randomUUID().toString();
        daemon.runSvn(
                new SvnBuildJob(
                        narrowed,
                        1,
                        "svn://svn.example.com/acme/trunk",
                        "42",
                        null,
                        null,
                        null,
                        "true",
                        60_000,
                        null,
                        List.of(),
                        0,
                        "files",
                        null),
                new Recorder(),
                () -> false);
        String narrowedArgv =
                Files.readString(buildRoot().resolve(narrowed).resolve("1").resolve("argv.txt"));
        assertTrue(
                narrowedArgv.contains("--depth\nfiles\n"),
                "a narrowing depth must reach the client as its own option: " + narrowedArgv);

        String infinite = UUID.randomUUID().toString();
        daemon.runSvn(
                new SvnBuildJob(
                        infinite,
                        1,
                        "svn://svn.example.com/acme/trunk",
                        "42",
                        null,
                        null,
                        null,
                        "true",
                        60_000,
                        null,
                        List.of(),
                        0,
                        "infinity",
                        null),
                new Recorder(),
                () -> false);
        String infiniteArgv =
                Files.readString(buildRoot().resolve(infinite).resolve("1").resolve("argv.txt"));
        assertFalse(
                infiniteArgv.contains("--depth"),
                "infinity is the client's default and must not be sent as an option: " + infiniteArgv);
    }

    @Test
    void theSvnTrustAnchorReachesTheClientAndIsRemovedWithTheBuild() throws Exception {
        Path fakeDir = Files.createDirectories(temp.resolve("fake-svn-anchor"));
        Path fakeSvn = fakeDir.resolve("svn");
        Files.writeString(fakeSvn, """
                #!/bin/sh
                if [ "$1" = "checkout" ]; then
                  for last in "$@"; do :; done
                  mkdir -p "$last"
                  printf '%s\n' "$@" > argv.txt
                  for arg in "$@"; do
                    case "$arg" in
                      servers:global:ssl-authority-files=*) cat "${arg#*=}" > anchor.txt ;;
                    esac
                  done
                  exit 0
                fi
                if [ "$1" = "info" ]; then
                  printf '42\n'
                  exit 0
                fi
                exit 9
                """);
        assertTrue(fakeSvn.toFile().setExecutable(true));
        SystemBuildDaemon daemon = new SystemBuildDaemon(buildRoot(), "git", null, fakeSvn.toString(), true);
        String configId = UUID.randomUUID().toString();
        String pem = "-----BEGIN CERTIFICATE-----\nMIIB\n-----END CERTIFICATE-----\n";
        SvnBuildJob job = new SvnBuildJob(
                configId,
                1,
                "https://svn.example.com/acme/trunk",
                "HEAD",
                null,
                null,
                null,
                "true",
                60_000,
                null,
                List.of(),
                0,
                null,
                pem);

        daemon.runSvn(job, new Recorder(), () -> false);

        Path buildDir = buildRoot().resolve(configId).resolve("1");
        String argv = Files.readString(buildDir.resolve("argv.txt"));
        assertTrue(
                argv.contains("servers:global:ssl-authority-files="),
                "the anchor must be named through the client's own option: " + argv);
        assertEquals(pem, Files.readString(buildDir.resolve("anchor.txt")), "the client read the row's own PEM");
        try (var left = Files.list(buildDir)) {
            assertTrue(
                    left.noneMatch(path -> path.getFileName().toString().startsWith("trust-")),
                    "the anchor file is a helper and does not outlive the build");
        }
    }

    @Test
    void anSvnPollAnswersTheRevisionAndLeavesNoWorkspace() throws Exception {
        Path fakeDir = Files.createDirectories(temp.resolve("fake-svn-info"));
        Path fakeSvn = fakeDir.resolve("svn");
        Files.writeString(fakeSvn, """
                #!/bin/sh
                if [ "$1" = "info" ] && [ "$2" = "--show-item" ]; then
                  cat > "$0.password"
                  printf '%s\n' "$@" > "$0.argv"
                  for arg in "$@"; do
                    case "$arg" in
                      servers:global:ssl-authority-files=*) cat "${arg#*=}" > "$0.anchor" ;;
                    esac
                  done
                  printf '42\n'
                  exit 0
                fi
                exit 9
                """);
        assertTrue(fakeSvn.toFile().setExecutable(true));
        SystemBuildDaemon daemon = new SystemBuildDaemon(buildRoot(), "git", null, fakeSvn.toString(), true);
        String pem = "-----BEGIN CERTIFICATE-----\nMIIB\n-----END CERTIFICATE-----\n";

        String revision = daemon.svnRevision(
                new SvnInfoJob("https://svn.example.com/acme/trunk", "HEAD", "svn-ops", "s3cret", null, pem, 10_000));

        assertEquals("42", revision);
        String argv = Files.readString(fakeDir.resolve("svn.argv"));
        assertTrue(argv.contains("--password-from-stdin"), argv);
        assertTrue(argv.contains("--username\nsvn-ops"), argv);
        assertFalse(argv.contains("s3cret"), "the password stays off the argument vector");
        assertTrue(argv.contains("servers:global:ssl-authority-files="), argv);
        assertEquals("s3cret\n", Files.readString(fakeDir.resolve("svn.password")));
        assertEquals(pem, Files.readString(fakeDir.resolve("svn.anchor")));
        try (var left = Files.list(buildRoot())) {
            assertEquals(0, left.count(), "the poll removes its own directory");
        }
    }

    @Test
    void anSvnPollFailureCarriesTheClientsReason() throws Exception {
        Path fakeDir = Files.createDirectories(temp.resolve("fake-svn-auth"));
        Path fakeSvn = fakeDir.resolve("svn");
        Files.writeString(fakeSvn, """
                #!/bin/sh
                cat > /dev/null
                printf 'svn: E170001: Authorization failed\n'
                exit 1
                """);
        assertTrue(fakeSvn.toFile().setExecutable(true));
        SystemBuildDaemon daemon = new SystemBuildDaemon(buildRoot(), "git", null, fakeSvn.toString(), true);

        BuildFailedException failure = assertThrows(
                BuildFailedException.class,
                () -> daemon.svnRevision(new SvnInfoJob(
                        "svn://svn.example.com/acme/trunk", "HEAD", "svn-ops", "s3cret", null, null, 10_000)));

        assertEquals("SVN_AUTH_FAILED", failure.reason());
    }

    @Test
    void aFailedCheckoutCarriesTheClientsReason() throws Exception {
        Path fakeDir = Files.createDirectories(temp.resolve("fake-svn-forbidden"));
        Path fakeSvn = fakeDir.resolve("svn");
        Files.writeString(fakeSvn, """
                #!/bin/sh
                cat > /dev/null
                printf 'svn: E175013: Access to /acme/trunk forbidden\n'
                exit 1
                """);
        assertTrue(fakeSvn.toFile().setExecutable(true));
        SystemBuildDaemon daemon = new SystemBuildDaemon(buildRoot(), "git", null, fakeSvn.toString(), true);
        SvnBuildJob job = new SvnBuildJob(
                UUID.randomUUID().toString(),
                1,
                "svn://svn.example.com/acme/trunk",
                "HEAD",
                "svn-ops",
                "s3cret",
                null,
                "true",
                60_000);

        BuildFailedException failure =
                assertThrows(BuildFailedException.class, () -> daemon.runSvn(job, new Recorder(), () -> false));

        assertEquals("SVN_FORBIDDEN", failure.reason());
    }

    @Test
    void aBuildClonesAndStreamsTheCommandsPipes() throws Exception {
        Path repo = repository("main");
        Recorder output = new Recorder();
        SystemBuildDaemon daemon = new SystemBuildDaemon(buildRoot());

        BuildOutcome outcome =
                daemon.run(job(repo, "main", "cat file.txt; echo oops >&2", 60_000), output, () -> false);

        assertEquals(0, outcome.exitCode());
        assertTrue(output.joined().contains("STDOUT:content"), "the cloned file is readable: " + output.joined());
        assertTrue(output.joined().contains("STDERR:oops"), "the two pipes keep their tags");
    }

    @Test
    void aNonZeroExitIsAResultNotAFailure() throws Exception {
        Path repo = repository("main");
        SystemBuildDaemon daemon = new SystemBuildDaemon(buildRoot());
        BuildOutcome outcome = daemon.run(job(repo, "main", "exit 7", 60_000), new Recorder(), () -> false);
        assertEquals(7, outcome.exitCode(), "a failed build is the operator's answer, not an exception");
    }

    @Test
    void aBuildReportsTheCommitItCheckedOut() throws Exception {
        Path repo = repository("main");
        SystemBuildDaemon daemon = new SystemBuildDaemon(buildRoot());

        BuildOutcome outcome = daemon.run(job(repo, "main", "true", 60_000), new Recorder(), () -> false);

        assertEquals(head(repo), outcome.commitSha(), "the outcome names the head the clone landed on");
        assertFalse(outcome.skipped(), "no expected commit means the command always runs");
    }

    @Test
    void anUnchangedHeadSkipsTheCommandAndSaysWhyInTheTranscript() throws Exception {
        Path repo = repository("main");
        SystemBuildDaemon daemon = new SystemBuildDaemon(buildRoot());
        Recorder output = new Recorder();

        BuildOutcome outcome = daemon.run(job(repo, "main", "exit 9", 60_000, head(repo)), output, () -> false);

        assertTrue(outcome.skipped(), "the branch head is the commit the last successful run built");
        assertNull(outcome.exitCode(), "nothing ran, so there is no exit code");
        assertEquals(head(repo), outcome.commitSha());
        assertTrue(
                output.joined().contains("Nothing to build"),
                "an empty transcript beside UP_TO_DATE would leave an operator guessing: " + output.joined());
    }

    @Test
    void aDifferentHeadStillRunsTheCommand() throws Exception {
        Path repo = repository("main");
        SystemBuildDaemon daemon = new SystemBuildDaemon(buildRoot());

        BuildOutcome outcome = daemon.run(
                job(repo, "main", "exit 9", 60_000, "1111111111111111111111111111111111111111"),
                new Recorder(),
                () -> false);

        assertFalse(outcome.skipped());
        assertEquals(9, outcome.exitCode(), "a new commit is built even though the command fails");
    }

    @Test
    void aFailureAfterTheCloneCarriesTheCommitItReached() throws Exception {
        Path repo = repository("main");
        SystemBuildDaemon daemon = new SystemBuildDaemon(buildRoot());

        BuildFailedException failure = assertThrows(
                BuildFailedException.class,
                () -> daemon.run(job(repo, "main", "sleep 30", 1_000), new Recorder(), () -> false));

        assertEquals("TIMED_OUT", failure.reason());
        assertEquals(head(repo), failure.commitSha(), "the history can name the commit the run reached");
    }

    @Test
    void aSuccessfulBuildCollectsFilesAndPacksDirectoriesForRelease() throws Exception {
        Path repo = repository("main");
        SystemBuildDaemon daemon = new SystemBuildDaemon(buildRoot());
        BuildJob job = artifactJob(
                repo,
                "main",
                "mkdir -p dist && echo jar > app.jar && echo inner > dist/inner.txt",
                List.of("app.jar", "dist"),
                0);

        BuildOutcome outcome = daemon.run(job, new Recorder(), () -> false);

        assertEquals(0, outcome.exitCode());
        Path runDir =
                buildRoot().resolveSibling("artifacts").resolve(job.configId()).resolve("1");
        assertTrue(Files.isRegularFile(runDir.resolve("artifact-0-app.jar")), "a file is copied as itself");
        Path archive = runDir.resolve("artifact-1-dist.tar.gz");
        assertTrue(Files.isRegularFile(archive), "a directory is packed, not copied");
        String listing = tarListing(archive);
        assertTrue(listing.contains("dist/inner.txt"), "the archive keeps the configured directory: " + listing);

        String manifest = Files.readString(runDir.resolve("manifest.txt"));
        assertTrue(manifest.startsWith("v2\n"), "the manifest names its own format: " + manifest);
        assertTrue(manifest.contains("file artifact-0-app.jar "), "the manifest carries the byte count: " + manifest);
        assertTrue(manifest.contains("file artifact-0-app.jar"));
        assertTrue(manifest.contains("dir artifact-1-dist.tar.gz"));
    }

    @Test
    void anArtifactTheBuildDidNotProduceFailsTheRunWithItsOwnReason() throws Exception {
        Path repo = repository("main");
        SystemBuildDaemon daemon = new SystemBuildDaemon(buildRoot());

        BuildFailedException failure = assertThrows(
                BuildFailedException.class,
                () -> daemon.run(
                        artifactJob(repo, "main", "true", List.of("missing.jar"), 0), new Recorder(), () -> false));

        assertEquals("ARTIFACT_MISSING", failure.reason(), "the configuration promised a file the workspace lacks");
    }

    @Test
    void theRetentionWindowPrunesOlderRunsOfTheSameConfigurationBeforeBuilding() throws Exception {
        Path repo = repository("main");
        SystemBuildDaemon daemon = new SystemBuildDaemon(buildRoot());
        BuildJob job = artifactJob(repo, "main", "true", List.of("file.txt"), 1);
        Path oldWorkspace = buildRoot().resolve(job.configId()).resolve("7").resolve("source");
        Path oldArtifacts =
                buildRoot().resolveSibling("artifacts").resolve(job.configId()).resolve("8");
        Files.createDirectories(oldWorkspace);
        Files.writeString(oldWorkspace.resolve("left.txt"), "old\n");
        Files.createDirectories(oldArtifacts);
        Files.writeString(oldArtifacts.resolve("manifest.txt"), "v1\nfile artifact-0-x\n");
        Files.setLastModifiedTime(
                buildRoot().resolve(job.configId()).resolve("7"),
                FileTime.from(Instant.now().minus(Duration.ofDays(2))));
        Files.setLastModifiedTime(oldArtifacts, FileTime.from(Instant.now().minus(Duration.ofDays(2))));
        Path notABuild = buildRoot().resolve(job.configId()).resolve("keep-me");
        Files.createDirectories(notABuild);

        assertEquals(0, daemon.run(job, new Recorder(), () -> false).exitCode());

        assertFalse(Files.exists(buildRoot().resolve(job.configId()).resolve("7")), "an expired workspace is gone");
        assertFalse(Files.exists(oldArtifacts), "an expired artifact directory is gone");
        assertTrue(Files.isDirectory(notABuild), "a name this code did not write is not pruned");
    }

    /** One tar archive's names, read with the same system tool that wrote it. */
    private static String tarListing(Path archive) throws Exception {
        Process process = new ProcessBuilder("tar", "-tzf", archive.toString())
                .redirectErrorStream(true)
                .start();
        assertTrue(process.waitFor(30, TimeUnit.SECONDS), "tar -t did not finish");
        assertEquals(0, process.exitValue(), "tar could not read the archive it wrote");
        return new String(process.getInputStream().readAllBytes());
    }

    @Test
    void theWorkspaceIsClearedBeforeEveryClone() throws Exception {
        Path repo = repository("main");
        SystemBuildDaemon daemon = new SystemBuildDaemon(buildRoot());
        String configId = UUID.randomUUID().toString();
        BuildJob first = new BuildJob(
                configId, 1, repo.toString(), "main", null, null, null, "echo left-behind > marker.txt", 60_000);
        daemon.run(first, new Recorder(), () -> false);
        Path source = buildRoot().resolve(configId).resolve("1").resolve("source");
        assertTrue(Files.exists(source.resolve("marker.txt")));

        BuildJob second =
                new BuildJob(configId, 2, repo.toString(), "main", null, null, null, "test ! -e marker.txt", 60_000);
        // A different build number is a different workspace; reuse the same number to prove the clear.
        BuildJob sameNumber =
                new BuildJob(configId, 1, repo.toString(), "main", null, null, null, "test ! -e marker.txt", 60_000);
        assertEquals(
                0,
                daemon.run(sameNumber, new Recorder(), () -> false).exitCode(),
                "the last build's marker must not survive into the next clone of the same workspace");
        assertEquals(0, daemon.run(second, new Recorder(), () -> false).exitCode());
    }

    @Test
    void aBadRefIsAGitFailure() throws Exception {
        Path repo = repository("main");
        SystemBuildDaemon daemon = new SystemBuildDaemon(buildRoot());
        BuildFailedException failure = assertThrows(
                BuildFailedException.class,
                () -> daemon.run(job(repo, "no-such-branch", "true", 60_000), new Recorder(), () -> false));
        assertEquals("GIT_FAILED", failure.reason());
    }

    @Test
    void aCancelBeforeTheCloneStopsTheBuild() throws Exception {
        Path repo = repository("main");
        SystemBuildDaemon daemon = new SystemBuildDaemon(buildRoot());
        BuildFailedException failure = assertThrows(
                BuildFailedException.class,
                () -> daemon.run(job(repo, "main", "true", 60_000), new Recorder(), () -> true));
        assertEquals("CANCELLED", failure.reason());
    }

    @Test
    void aDeadlineKillsALongCommand() throws Exception {
        Path repo = repository("main");
        SystemBuildDaemon daemon = new SystemBuildDaemon(buildRoot());
        BuildFailedException failure = assertThrows(
                BuildFailedException.class,
                () -> daemon.run(job(repo, "main", "sleep 30", 1_000), new Recorder(), () -> false));
        assertEquals("TIMED_OUT", failure.reason());
    }

    @Test
    void aWorkspaceNameThatIsNotAUuidIsRefusedAtTheJobBoundary() {
        // The job record is the first gate; the daemon re-checks at the filesystem boundary because a
        // directory name is the one thing a malformed frame must never become.
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildJob("../escape", 1, "https://h/p", "main", null, null, null, "true", 60_000));
        assertThrows(
                IllegalArgumentException.class,
                () -> new BuildJob(
                        UUID.randomUUID().toString(), 0, "https://h/p", "main", null, null, null, "true", 60_000));
    }

    @Test
    void aPasswordTravelsByAskpassAndEnvironmentNeverByUrl() throws Exception {
        Path repo = repository("main");
        Path fakeDir = Files.createDirectories(temp.resolve("fake-git"));
        Path fakeGit = fakeDir.resolve("git");
        // The fake git records what the helpers offered, answers the askpass prompts, and creates the
        // source directory so the command phase can run. It writes next to itself: no environment needed.
        Files.writeString(fakeGit, """
                #!/bin/sh
                here=$(dirname "$0")
                if [ "$1" = "--version" ]; then echo "fake git"; exit 0; fi
if [ "$1" = "rev-parse" ]; then echo 0123456789abcdef0123456789abcdef01234567; exit 0; fi
                printf '%s' "$LIGHTNINGPOM_GIT_USERNAME" > "$here/username"
                printf '%s' "$LIGHTNINGPOM_GIT_PASSWORD" > "$here/password"
                printf '%s' "$GIT_ASKPASS" > "$here/askpath"
                cat "$GIT_ASKPASS" > "$here/askpass-content"
                "$GIT_ASKPASS" "Username for 'https://x': " > "$here/ask-user"
                "$GIT_ASKPASS" "Password for 'https://x': " > "$here/ask-pass"
                eval last=\\${$#}
                mkdir -p "$last"
                exit 0
                """);
        assertTrue(fakeGit.toFile().setExecutable(true));

        SystemBuildDaemon daemon = new SystemBuildDaemon(buildRoot(), fakeGit.toString());
        BuildJob withSecret = new BuildJob(
                UUID.randomUUID().toString(),
                1,
                repo.toString(),
                "main",
                "the-user",
                "the-secret",
                null,
                "true",
                60_000);
        assertEquals(0, daemon.run(withSecret, new Recorder(), () -> false).exitCode());

        assertEquals("the-user", Files.readString(fakeDir.resolve("username")));
        assertEquals("the-secret", Files.readString(fakeDir.resolve("password")));
        assertEquals(
                "the-user",
                Files.readString(fakeDir.resolve("ask-user")),
                "the askpass script answers the username prompt from the environment");
        assertEquals("the-secret", Files.readString(fakeDir.resolve("ask-pass")));
        String askpassScript = Files.readString(fakeDir.resolve("askpass-content"));
        assertFalse(askpassScript.contains("the-secret"), "the script's own text holds no secret");
        assertFalse(
                Files.exists(Path.of(Files.readString(fakeDir.resolve("askpath")))),
                "the helper is removed when the build ends");
    }

    @Test
    void aPrivateKeyTravelsAsAnOwnerOnlyIdentityFileRemovedAfterwards() throws Exception {
        Path repo = repository("main");
        Path fakeDir = Files.createDirectories(temp.resolve("fake-git-key"));
        Path fakeGit = fakeDir.resolve("git");
        Files.writeString(fakeGit, """
                #!/bin/sh
                here=$(dirname "$0")
                if [ "$1" = "--version" ]; then echo "fake git"; exit 0; fi
if [ "$1" = "rev-parse" ]; then echo 0123456789abcdef0123456789abcdef01234567; exit 0; fi
                printf '%s' "$GIT_SSH_COMMAND" > "$here/ssh-command"
                key=$(printf '%s' "$GIT_SSH_COMMAND" | sed -n "s/^ssh -i '\\([^']*\\)' .*/\\1/p")
                cat "$key" > "$here/key-content"
                stat -f '%Lp' "$key" > "$here/key-mode" 2>/dev/null || stat -c '%a' "$key" > "$here/key-mode"
                eval last=\\${$#}
                mkdir -p "$last"
                exit 0
                """);
        assertTrue(fakeGit.toFile().setExecutable(true));

        SystemBuildDaemon daemon = new SystemBuildDaemon(temp.resolve("build root"), fakeGit.toString());
        String key = "-----BEGIN OPENSSH PRIVATE KEY-----\nsecret-material\n-----END OPENSSH PRIVATE KEY-----";
        BuildJob withKey = new BuildJob(
                UUID.randomUUID().toString(), 1, repo.toString(), "main", "git", null, key, "true", 60_000);
        assertEquals(
                0,
                daemon.run(withKey, new Recorder(), () -> false).exitCode(),
                "a build root with a space in it is a path an operator may choose");

        String sshCommand = Files.readString(fakeDir.resolve("ssh-command"));
        assertTrue(sshCommand.contains("IdentitiesOnly=yes"));
        assertTrue(sshCommand.contains("StrictHostKeyChecking=accept-new"));
        assertEquals(key + "\n", Files.readString(fakeDir.resolve("key-content")));
        assertEquals(
                "600",
                Files.readString(fakeDir.resolve("key-mode")).trim(),
                "the identity file is owner-only while it exists");
        String keyPath = quotedPath(sshCommand);
        assertFalse(Files.exists(Path.of(keyPath)), "the identity file is removed when the build ends");
    }

    /** The identity path is one quoted shell word, so a space in the build root cannot split it. */
    private static String quotedPath(String command) {
        int open = command.indexOf('\'');
        int close = command.indexOf('\'', open + 1);
        assertTrue(open > 0 && close > open, "the identity path is quoted: " + command);
        return command.substring(open + 1, close);
    }

    @Test
    void helpersAreRemovedEvenWhenTheCloneFails() throws Exception {
        Path fakeDir = Files.createDirectories(temp.resolve("fake-git-fail"));
        Path fakeGit = fakeDir.resolve("git");
        Files.writeString(fakeGit, """
                #!/bin/sh
                here=$(dirname "$0")
                if [ "$1" = "--version" ]; then echo "fake git"; exit 0; fi
if [ "$1" = "rev-parse" ]; then echo 0123456789abcdef0123456789abcdef01234567; exit 0; fi
                printf '%s' "$GIT_ASKPASS" > "$here/askpath"
                exit 128
                """);
        assertTrue(fakeGit.toFile().setExecutable(true));

        SystemBuildDaemon daemon = new SystemBuildDaemon(buildRoot(), fakeGit.toString());
        BuildJob withSecret =
                new BuildJob(UUID.randomUUID().toString(), 1, "https://h/p", "main", "u", "p", null, "true", 60_000);
        BuildFailedException failure =
                assertThrows(BuildFailedException.class, () -> daemon.run(withSecret, new Recorder(), () -> false));
        assertEquals("GIT_FAILED", failure.reason());
        assertFalse(
                Files.exists(Path.of(Files.readString(fakeDir.resolve("askpath")))),
                "a failed build must not leave a credential helper behind");
    }

    @Test
    void aContainerBuildRunsInTheClonedWorkspaceAndTagsWhatTheJobNames() throws Exception {
        Path repo = repositoryWithDockerfile("main");
        Recorder output = new Recorder();
        FakeEngine engine = new FakeEngine();
        SystemBuildDaemon daemon = new SystemBuildDaemon(buildRoot(), "git", engine);

        BuildOutcome outcome = daemon.run(dockerJob(repo, "main", "Dockerfile", "team/app:1.2"), output, () -> false);

        assertEquals(0, outcome.exitCode());
        assertEquals("team/app:1.2", engine.tag, "the tag is the job's, not a default");
        assertEquals("Dockerfile", engine.dockerfile);
        assertTrue(
                engine.context.endsWith(Path.of("source")),
                "the context is the clone the build session already made: " + engine.context);
        assertTrue(output.joined().contains("Step 1/1 : FROM alpine"), "engine lines reach the transcript");
        assertTrue(output.joined().contains("Successfully built sha256:built"), "the id is in the transcript");
    }

    @Test
    void aDockerfileTheCloneDoesNotContainIsItsOwnReason() throws Exception {
        Path repo = repository("main");
        FakeEngine engine = new FakeEngine();
        SystemBuildDaemon daemon = new SystemBuildDaemon(buildRoot(), "git", engine);

        BuildFailedException e = assertThrows(
                BuildFailedException.class,
                () -> daemon.run(
                        dockerJob(repo, "main", "docker/Dockerfile", "team/app"), new Recorder(), () -> false));
        assertEquals("DOCKERFILE_MISSING", e.reason());
        assertFalse(engine.called, "the engine is not asked to build a context with no Dockerfile");
    }

    @Test
    void aRunnerWithoutAnEngineSaysSoBeforeTheCloneIsWasted() throws Exception {
        Path repo = repositoryWithDockerfile("main");
        SystemBuildDaemon daemon = new SystemBuildDaemon(buildRoot());

        BuildFailedException e = assertThrows(
                BuildFailedException.class,
                () -> daemon.run(dockerJob(repo, "main", "Dockerfile", "team/app"), new Recorder(), () -> false));
        assertEquals("DOCKER_UNAVAILABLE", e.reason());
    }

    @Test
    void aCancelledContainerBuildEndsAsCancelledNotAsAnEngineFailure() throws Exception {
        Path repo = repositoryWithDockerfile("main");
        FakeEngine engine = new FakeEngine();
        engine.cancel = true;
        SystemBuildDaemon daemon = new SystemBuildDaemon(buildRoot(), "git", engine);

        BuildFailedException e = assertThrows(
                BuildFailedException.class,
                () -> daemon.run(dockerJob(repo, "main", "Dockerfile", "team/app"), new Recorder(), () -> true));
        assertEquals("CANCELLED", e.reason());
    }

    /**
     * The other half of the same catch: an engine that dies without a cancel is a build failure, not a
     * cancellation. Pinned because a daemon that answered CANCELLED for every engine error would read as
     * correct on the cancelled case above while telling an operator the control plane stopped a build that
     * nobody stopped.
     */
    @Test
    void anEngineThatDiesWithoutACancelIsADockerFailureNotACancellation() throws Exception {
        Path repo = repositoryWithDockerfile("main");
        FakeEngine engine = new FakeEngine();
        engine.fail = true;
        SystemBuildDaemon daemon = new SystemBuildDaemon(buildRoot(), "git", engine);

        BuildFailedException e = assertThrows(
                BuildFailedException.class,
                () -> daemon.run(dockerJob(repo, "main", "Dockerfile", "team/app"), new Recorder(), () -> false));
        assertEquals("DOCKER_FAILED", e.reason());
    }

    @Test
    void aPushRunsAfterTheBuildWithTheCredentialTheJobCarries() throws Exception {
        Path repo = repositoryWithDockerfile("main");
        Recorder output = new Recorder();
        FakeEngine engine = new FakeEngine();
        SystemBuildDaemon daemon = new SystemBuildDaemon(buildRoot(), "git", engine);

        BuildOutcome outcome = daemon.run(
                pushingJob(repo, "main", "Dockerfile", "registry.example.com/team/app:1.2"), output, () -> false);

        assertEquals(0, outcome.exitCode());
        assertEquals("registry.example.com/team/app:1.2", engine.pushedTag);
        assertEquals("registry.example.com", engine.pushedHost);
        assertEquals("robot", engine.pushedUsername);
        assertTrue(output.joined().contains("Pushing"), "the push's own lines reach the transcript");
    }

    @Test
    void aRefusedPushIsItsOwnReasonNotABuildFailure() throws Exception {
        Path repo = repositoryWithDockerfile("main");
        FakeEngine engine = new FakeEngine();
        engine.refusePush = true;
        SystemBuildDaemon daemon = new SystemBuildDaemon(buildRoot(), "git", engine);

        BuildFailedException e = assertThrows(
                BuildFailedException.class,
                () -> daemon.run(
                        pushingJob(repo, "main", "Dockerfile", "registry.example.com/team/app"),
                        new Recorder(),
                        () -> false));
        assertEquals("PUSH_FAILED", e.reason());
    }

    /** The engine's build verb, answering without Docker; the context, tag and Dockerfile are the witnesses. */
    private static final class FakeEngine implements DockerBuildDaemon {

        private Path context;
        private String dockerfile;
        private String tag;
        private boolean called;
        private boolean cancel;
        private boolean fail;
        private String pushedTag;
        private String pushedHost;
        private String pushedUsername;
        private boolean refusePush;

        @Override
        public String buildImage(
                Path contextDir,
                String dockerfile,
                String imageTag,
                long timeoutMillis,
                Consumer<Progress> progress,
                BooleanSupplier cancelled) {
            this.called = true;
            this.context = contextDir;
            this.dockerfile = dockerfile;
            this.tag = imageTag;
            progress.accept(new Progress("Step 1/1 : FROM alpine", 0, 0));
            if (cancel || cancelled.getAsBoolean()) {
                throw new DockerUnavailableException("cancelled by the control plane", null);
            }
            if (fail) {
                throw new DockerUnavailableException("the daemon is gone", null);
            }
            return "sha256:built";
        }

        @Override
        public void pushImage(
                String imageTag,
                String registryHost,
                DockerRegistryCredentials credentials,
                long timeoutMillis,
                Consumer<Progress> progress,
                BooleanSupplier cancelled) {
            this.pushedTag = imageTag;
            this.pushedHost = registryHost;
            this.pushedUsername = credentials.username();
            progress.accept(new Progress("Pushing", 0, 0));
            if (refusePush) {
                throw new DockerUnavailableException("denied", null);
            }
        }
    }
}
