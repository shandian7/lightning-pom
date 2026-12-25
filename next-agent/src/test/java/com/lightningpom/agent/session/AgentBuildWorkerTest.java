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
package com.lightningpom.agent.session;

import static com.lightningpom.core.port.BuildDaemon.Output;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.build.BuildFailedException;
import com.lightningpom.core.build.BuildJob;
import com.lightningpom.core.build.BuildOutcome;
import com.lightningpom.core.build.SvnBuildJob;
import com.lightningpom.core.build.SvnInfoJob;
import com.lightningpom.core.port.BuildDaemon;
import com.lightningpom.protocol.BuildCancel;
import com.lightningpom.protocol.BuildEnd;
import com.lightningpom.protocol.BuildLogChunk;
import com.lightningpom.protocol.BuildLogStream;
import com.lightningpom.protocol.BuildOpen;
import com.lightningpom.protocol.DockerBuildOpen;
import com.lightningpom.protocol.DockerPullAuth;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.StageActivityEntry;
import com.lightningpom.protocol.SvnBuildOpen;
import com.lightningpom.protocol.SvnInfoRequest;
import com.lightningpom.protocol.SvnInfoResult;
import com.lightningpom.session.DecodedFrame;
import com.lightningpom.session.FrameCodec;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

/**
 * The build worker's own claims, named where they live: one slot per machine, chunks numbered from one
 * across both streams, one end frame whatever ended the build, and a log budget that stops the chunks
 * without stopping the command.
 *
 * <p>The daemon is a fake so the frame lifecycle is observable without a git binary; the real clone and
 * execution are measured by the runner's own suite. The transport is a recorder, the same shape the outbox
 * test uses.
 */
class AgentBuildWorkerTest {

    private static final FrameCodec CODEC = new FrameCodec();
    private static final String CONFIG_ID = "3f2b8c1e-9d4a-4e7f-8a1b-2c3d4e5f6a7b";
    private static final String SHA = "0123456789abcdef0123456789abcdef01234567";

    private static BuildOpen open(String requestId) {
        return new BuildOpen(requestId, CONFIG_ID, 1, "https://git.example.com/t/a.git", "main", null, "true", 60_000);
    }

    private static BuildOpen open(String requestId, String expectedCommit) {
        return new BuildOpen(
                requestId,
                CONFIG_ID,
                1,
                "https://git.example.com/t/a.git",
                "main",
                null,
                "true",
                60_000,
                expectedCommit);
    }

    @Test
    void aSuccessfulBuildNumbersItsChunksAndEndsWithTheExitCode() throws Exception {
        RecordingWebSocket transport = new RecordingWebSocket();
        ExecutorService commands = Executors.newVirtualThreadPerTaskExecutor();
        AgentBuildWorker worker = new AgentBuildWorker(
                (job, output, cancelled) -> {
                    output.line(BuildLogStream.STDOUT, "one\n");
                    output.line(BuildLogStream.STDERR, "two\n");
                    return BuildOutcome.exited(3, SHA);
                },
                commands,
                new AgentFrameSender(() -> transport, () -> true));

        worker.open(open("r1"));
        awaitEnd(transport);

        List<DecodedFrame> frames = frames(transport);
        assertEquals(MsgType.BUILD_LOG_CHUNK, frames.get(0).type());
        BuildLogChunk first = CODEC.body(frames.get(0), BuildLogChunk.class);
        assertEquals(1, first.sequence());
        assertEquals(BuildLogStream.STDOUT, first.stream());
        BuildLogChunk second = CODEC.body(frames.get(1), BuildLogChunk.class);
        assertEquals(2, second.sequence(), "the sequence crosses both streams, it is not per pipe");
        assertEquals(BuildLogStream.STDERR, second.stream());
        BuildEnd end = CODEC.body(frames.get(2), BuildEnd.class);
        assertEquals(3, end.exitCode());
        assertNull(end.failed());
        assertTrue(!end.logTruncated());
        assertEquals(SHA, end.commitSha(), "the commit the clone landed on travels with the outcome");
        assertTrue(!end.skipped());
        commands.shutdownNow();
    }

    @Test
    void aSkippedOutcomeEndsWithTheCommitAndNoExitCode() throws Exception {
        RecordingWebSocket transport = new RecordingWebSocket();
        ExecutorService commands = Executors.newVirtualThreadPerTaskExecutor();
        AtomicReference<BuildJob> seen = new AtomicReference<>();
        AgentBuildWorker worker = new AgentBuildWorker(
                (job, output, cancelled) -> {
                    seen.set(job);
                    return BuildOutcome.upToDate(SHA);
                },
                commands,
                new AgentFrameSender(() -> transport, () -> true));

        worker.open(open("r-skip", SHA));
        BuildEnd end = awaitEndFor(transport, "r-skip");

        assertEquals(SHA, seen.get().expectedCommit(), "the open frame's expected commit reaches the daemon");
        assertTrue(end.skipped(), "the command was deliberately not run");
        assertNull(end.exitCode());
        assertNull(end.failed());
        assertEquals(SHA, end.commitSha());
        commands.shutdownNow();
    }

    @Test
    void theArtifactWindowReachesTheJob() throws Exception {
        RecordingWebSocket transport = new RecordingWebSocket();
        ExecutorService commands = Executors.newVirtualThreadPerTaskExecutor();
        AtomicReference<BuildJob> seen = new AtomicReference<>();
        AgentBuildWorker worker = new AgentBuildWorker(
                (job, output, cancelled) -> {
                    seen.set(job);
                    return BuildOutcome.exited(0, SHA);
                },
                commands,
                new AgentFrameSender(() -> transport, () -> true));

        worker.open(new BuildOpen(
                "r-art",
                CONFIG_ID,
                1,
                "https://git.example.com/t/a.git",
                "main",
                null,
                "true",
                60_000,
                null,
                List.of("target/app.jar", "dist"),
                14));
        awaitEndFor(transport, "r-art");

        assertEquals(List.of("target/app.jar", "dist"), seen.get().artifactPaths());
        assertEquals(14, seen.get().retentionDays(), "the retention window is the runner's to apply");
        commands.shutdownNow();
    }

    @Test
    void aFailureAfterTheCloneCarriesTheCommitItFailedOn() throws Exception {
        RecordingWebSocket transport = new RecordingWebSocket();
        ExecutorService commands = Executors.newVirtualThreadPerTaskExecutor();
        AgentBuildWorker worker = new AgentBuildWorker(
                (job, output, cancelled) -> {
                    throw new BuildFailedException("TIMED_OUT", "the deadline killed the build", null, SHA);
                },
                commands,
                new AgentFrameSender(() -> transport, () -> true));

        worker.open(open("r1"));
        BuildEnd end = awaitEndFor(transport, "r1");

        assertEquals("TIMED_OUT", end.failed());
        assertEquals(SHA, end.commitSha(), "the history can name the commit a failed run reached");
        commands.shutdownNow();
    }

    @Test
    void aSecondOpenWhileOneRunsIsBusyNotQueued() throws Exception {
        RecordingWebSocket transport = new RecordingWebSocket();
        ExecutorService commands = Executors.newVirtualThreadPerTaskExecutor();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AgentBuildWorker worker = new AgentBuildWorker(
                (job, output, cancelled) -> {
                    started.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return BuildOutcome.exited(0, SHA);
                },
                commands,
                new AgentFrameSender(() -> transport, () -> true));

        worker.open(open("r1"));
        assertTrue(started.await(5, TimeUnit.SECONDS));
        worker.open(open("r2"));
        // The BUSY end for r2 arrives while r1 still runs.
        BuildEnd busy = awaitEndFor(transport, "r2");
        assertEquals("BUSY", busy.failed());
        assertNull(busy.exitCode());
        release.countDown();
        awaitEndFor(transport, "r1");
        commands.shutdownNow();
    }

    @Test
    void aPlatformFailureEndsWithTheReasonAndNoExitCode() throws Exception {
        RecordingWebSocket transport = new RecordingWebSocket();
        ExecutorService commands = Executors.newVirtualThreadPerTaskExecutor();
        AgentBuildWorker worker = new AgentBuildWorker(
                (job, output, cancelled) -> {
                    throw new BuildFailedException("GIT_FAILED", "git clone exited 128");
                },
                commands,
                new AgentFrameSender(() -> transport, () -> true));

        worker.open(open("r1"));
        BuildEnd end = awaitEndFor(transport, "r1");
        assertEquals("GIT_FAILED", end.failed());
        assertNull(end.exitCode(), "a clone that failed has no command exit to report");
        commands.shutdownNow();
    }

    @Test
    void anUnexpectedRunnerFailureIsItsOwnReason() throws Exception {
        RecordingWebSocket transport = new RecordingWebSocket();
        ExecutorService commands = Executors.newVirtualThreadPerTaskExecutor();
        AgentBuildWorker worker = new AgentBuildWorker(
                (job, output, cancelled) -> {
                    throw new IllegalStateException("a bug in the daemon");
                },
                commands,
                new AgentFrameSender(() -> transport, () -> true));

        worker.open(open("r1"));
        BuildEnd end = awaitEndFor(transport, "r1");
        assertEquals("RUNNER_ERROR", end.failed());
        commands.shutdownNow();
    }

    @Test
    void aCancelReachesTheDaemonAsTheStopSignal() throws Exception {
        RecordingWebSocket transport = new RecordingWebSocket();
        ExecutorService commands = Executors.newVirtualThreadPerTaskExecutor();
        AtomicBoolean sawCancel = new AtomicBoolean();
        CountDownLatch started = new CountDownLatch(1);
        AgentBuildWorker worker = new AgentBuildWorker(
                (job, output, cancelled) -> {
                    started.countDown();
                    while (!cancelled.getAsBoolean()) {
                        Thread.onSpinWait();
                    }
                    sawCancel.set(true);
                    throw new BuildFailedException("CANCELLED", "stopped");
                },
                commands,
                new AgentFrameSender(() -> transport, () -> true));

        worker.open(open("r1"));
        assertTrue(started.await(5, TimeUnit.SECONDS));
        worker.cancel(new BuildCancel("r1"));
        BuildEnd end = awaitEndFor(transport, "r1");
        assertTrue(sawCancel.get());
        assertEquals("CANCELLED", end.failed());
        commands.shutdownNow();
    }

    @Test
    void outputPastTheLogBudgetStopsTheChunksAndSaysSo() throws Exception {
        RecordingWebSocket transport = new RecordingWebSocket();
        ExecutorService commands = Executors.newVirtualThreadPerTaskExecutor();
        String slice = "x".repeat(BuildLogChunk.MAX_TEXT_CHARS);
        AgentBuildWorker worker = new AgentBuildWorker(
                (job, output, cancelled) -> {
                    // 8 MiB budget / 16k chars per chunk = 512 chunks; push well past it.
                    for (int i = 0; i < 700; i++) {
                        output.line(BuildLogStream.STDOUT, slice);
                    }
                    return BuildOutcome.exited(0, SHA);
                },
                commands,
                new AgentFrameSender(() -> transport, () -> true));

        worker.open(open("r1"));
        BuildEnd end = awaitEndFor(transport, "r1");
        assertTrue(end.logTruncated(), "the end frame must say the transcript is not the whole output");
        long chunks = frames(transport).stream()
                .filter(f -> f.type() == MsgType.BUILD_LOG_CHUNK)
                .count();
        // 8 MiB / 16,000 bytes per chunk = 524 whole chunks; the 525th would cross the budget.
        assertEquals(524, chunks, "the budget stops the chunks at the measured boundary");
        commands.shutdownNow();
    }

    @Test
    void aLongLineIsSplitWithoutBreakingASurrogatePair() throws Exception {
        RecordingWebSocket transport = new RecordingWebSocket();
        ExecutorService commands = Executors.newVirtualThreadPerTaskExecutor();
        // A surrogate pair straddling the chunk boundary must travel whole.
        String text = "a".repeat(BuildLogChunk.MAX_TEXT_CHARS - 1) + "\uD83D\uDE00" + "tail";
        AgentBuildWorker worker = new AgentBuildWorker(
                (job, output, cancelled) -> {
                    output.line(BuildLogStream.STDOUT, text);
                    return BuildOutcome.exited(0, SHA);
                },
                commands,
                new AgentFrameSender(() -> transport, () -> true));

        worker.open(open("r1"));
        awaitEndFor(transport, "r1");
        StringBuilder joined = new StringBuilder();
        for (DecodedFrame frame : frames(transport)) {
            if (frame.type() == MsgType.BUILD_LOG_CHUNK) {
                joined.append(CODEC.body(frame, BuildLogChunk.class).text());
            }
        }
        assertEquals(text, joined.toString(), "splitting must lose nothing and break no pair");
        commands.shutdownNow();
    }

    @Test
    void anActivityReportNamesTheRunningBuildAndTheStopItWasGiven() throws Exception {
        RecordingWebSocket transport = new RecordingWebSocket();
        ExecutorService commands = Executors.newVirtualThreadPerTaskExecutor();
        CountDownLatch started = new CountDownLatch(1);
        AgentBuildWorker worker = new AgentBuildWorker(
                (job, output, cancelled) -> {
                    started.countDown();
                    while (!cancelled.getAsBoolean()) {
                        Thread.onSpinWait();
                    }
                    throw new BuildFailedException("CANCELLED", "stopped");
                },
                commands,
                new AgentFrameSender(() -> transport, () -> true));

        worker.open(open("r1"));
        assertTrue(started.await(5, TimeUnit.SECONDS));
        // Before any stop frame the runner knows the id it was handed and nothing else: the pipeline identity
        // only ever travels in the cancel, which is exactly what makes the identityless report honest.
        StageActivityEntry identityless = worker.activity();
        assertEquals("r1", identityless.targetId());
        assertNull(identityless.runId());

        worker.cancel(new BuildCancel("r1", "run-1", "stage-1", 2, "token-1", true));
        StageActivityEntry known = worker.activity();
        assertEquals("r1", known.targetId());
        assertEquals("run-1", known.runId());
        assertEquals("stage-1", known.stageRunId());
        assertEquals(2, known.attempt());
        assertEquals("token-1", known.ackToken());
        commands.shutdownNow();
    }

    @Test
    void anEndedSessionCancelsTheBuildAndSendsNothing() throws Exception {
        RecordingWebSocket transport = new RecordingWebSocket();
        ExecutorService commands = Executors.newVirtualThreadPerTaskExecutor();
        CountDownLatch started = new CountDownLatch(1);
        AtomicBoolean sawCancel = new AtomicBoolean();
        AgentBuildWorker worker = new AgentBuildWorker(
                (job, output, cancelled) -> {
                    started.countDown();
                    while (!cancelled.getAsBoolean()) {
                        Thread.onSpinWait();
                    }
                    sawCancel.set(true);
                    throw new BuildFailedException("CANCELLED", "session gone");
                },
                commands,
                new AgentFrameSender(() -> transport, () -> true));

        worker.open(open("r1"));
        assertTrue(started.await(5, TimeUnit.SECONDS));
        worker.sessionEnded();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!sawCancel.get() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertTrue(sawCancel.get(), "the ended session's cancel flag must reach the daemon");
        // Give the worker a moment to (not) send: the socket is gone, no end frame belongs on it.
        Thread.sleep(200);
        assertEquals(0, frames(transport).size());
        commands.shutdownNow();
    }

    @Test
    void anSvnPollIsAnsweredWhileABuildHoldsTheSlot() throws Exception {
        RecordingWebSocket transport = new RecordingWebSocket();
        ExecutorService commands = Executors.newVirtualThreadPerTaskExecutor();
        CountDownLatch buildStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        BuildDaemon daemon = new BuildDaemon() {
            @Override
            public BuildOutcome run(BuildJob job, Output output, BooleanSupplier cancelled) {
                throw new UnsupportedOperationException("a git build is not opened here");
            }

            @Override
            public boolean supportsSvn() {
                return true;
            }

            @Override
            public BuildOutcome runSvn(SvnBuildJob job, Output output, BooleanSupplier cancelled) {
                buildStarted.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return BuildOutcome.exited(0, null, "42");
            }

            @Override
            public String svnRevision(SvnInfoJob job) {
                return "43";
            }
        };
        AgentBuildWorker worker =
                new AgentBuildWorker(daemon, commands, new AgentFrameSender(() -> transport, () -> true));

        worker.openSvn(new SvnBuildOpen(
                "build-1", CONFIG_ID, 1, "svn://svn.example.com/acme/trunk", null, null, "true", 60_000));
        assertTrue(buildStarted.await(5, TimeUnit.SECONDS));
        worker.info(new SvnInfoRequest("poll-1", "svn://svn.example.com/acme/trunk", null, null));

        SvnInfoResult answer = awaitInfoFor(transport, "poll-1");
        assertEquals("43", answer.revision(), "the poll must not wait behind the one build slot");
        release.countDown();
        awaitEndFor(transport, "build-1");
        commands.shutdownNow();
    }

    @Test
    void anSvnPollFailureEndsWithTheReason() throws Exception {
        RecordingWebSocket transport = new RecordingWebSocket();
        ExecutorService commands = Executors.newVirtualThreadPerTaskExecutor();
        BuildDaemon daemon = new BuildDaemon() {
            @Override
            public BuildOutcome run(BuildJob job, Output output, BooleanSupplier cancelled) {
                throw new UnsupportedOperationException("no build is opened here");
            }

            @Override
            public boolean supportsSvn() {
                return true;
            }

            @Override
            public String svnRevision(SvnInfoJob job) {
                throw new BuildFailedException("SVN_FORBIDDEN", "access denied");
            }
        };
        AgentBuildWorker worker =
                new AgentBuildWorker(daemon, commands, new AgentFrameSender(() -> transport, () -> true));

        worker.info(new SvnInfoRequest("poll-1", "svn://svn.example.com/acme/trunk", null, null));

        SvnInfoResult answer = awaitInfoFor(transport, "poll-1");
        assertEquals("SVN_FORBIDDEN", answer.failed());
        commands.shutdownNow();
    }

    private static List<DecodedFrame> frames(RecordingWebSocket transport) {
        List<DecodedFrame> out = new ArrayList<>();
        synchronized (transport.texts) {
            for (String text : transport.texts) {
                out.add(CODEC.decode(text));
            }
        }
        return out;
    }

    private static void awaitEnd(RecordingWebSocket transport) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            if (frames(transport).stream().anyMatch(f -> f.type() == MsgType.BUILD_END)) {
                return;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("no end frame arrived");
    }

    private static BuildEnd awaitEndFor(RecordingWebSocket transport, String requestId) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            for (DecodedFrame frame : frames(transport)) {
                if (frame.type() == MsgType.BUILD_END) {
                    BuildEnd end = CODEC.body(frame, BuildEnd.class);
                    if (end.requestId().equals(requestId)) {
                        return end;
                    }
                }
            }
            Thread.sleep(10);
        }
        throw new AssertionError("no end frame for " + requestId);
    }

    private static SvnInfoResult awaitInfoFor(RecordingWebSocket transport, String requestId)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            for (DecodedFrame frame : frames(transport)) {
                if (frame.type() == MsgType.SVN_INFO_RESULT) {
                    SvnInfoResult answer = CODEC.body(frame, SvnInfoResult.class);
                    if (answer.requestId().equals(requestId)) {
                        return answer;
                    }
                }
            }
            Thread.sleep(10);
        }
        throw new AssertionError("no svn info answer for " + requestId);
    }

    private static final class RecordingWebSocket implements WebSocket {

        private final List<String> texts = new ArrayList<>();

        @Override
        public CompletableFuture<WebSocket> sendText(CharSequence data, boolean last) {
            synchronized (texts) {
                texts.add(data.toString());
            }
            return CompletableFuture.completedFuture(this);
        }

        @Override
        public void abort() {
            throw new AssertionError("a recording transport must not be aborted by a successful send");
        }

        @Override
        public void request(long n) {}

        @Override
        public CompletableFuture<WebSocket> sendBinary(ByteBuffer data, boolean last) {
            throw new UnsupportedOperationException("not reached by the send path");
        }

        @Override
        public CompletableFuture<WebSocket> sendPing(ByteBuffer message) {
            throw new UnsupportedOperationException("not reached by the send path");
        }

        @Override
        public CompletableFuture<WebSocket> sendPong(ByteBuffer message) {
            throw new UnsupportedOperationException("not reached by the send path");
        }

        @Override
        public CompletableFuture<WebSocket> sendClose(int statusCode, String reason) {
            return CompletableFuture.completedFuture(this);
        }

        @Override
        public boolean isInputClosed() {
            return false;
        }

        @Override
        public boolean isOutputClosed() {
            return false;
        }

        @Override
        public String getSubprotocol() {
            return "";
        }
    }

    private static DockerBuildOpen dockerOpen(String requestId) {
        return new DockerBuildOpen(
                requestId,
                CONFIG_ID,
                1,
                "https://git.example.com/t/a.git",
                "main",
                null,
                "docker/Dockerfile",
                "team/app:1.2",
                60_000);
    }

    @Test
    void aContainerOpenTravelsAsADockerJobWithoutACommand() throws Exception {
        RecordingWebSocket transport = new RecordingWebSocket();
        ExecutorService commands = Executors.newVirtualThreadPerTaskExecutor();
        AtomicReference<BuildJob> seen = new AtomicReference<>();
        AgentBuildWorker worker = new AgentBuildWorker(
                new BuildDaemon() {
                    @Override
                    public BuildOutcome run(BuildJob job, Output output, BooleanSupplier cancelled) {
                        seen.set(job);
                        output.line(BuildLogStream.STDOUT, "Step 1/1 : FROM alpine\n");
                        return BuildOutcome.exited(0, SHA);
                    }

                    @Override
                    public boolean supportsDocker() {
                        return true;
                    }
                },
                commands,
                new AgentFrameSender(() -> transport, () -> true));

        worker.openDocker(dockerOpen("r-docker"));
        awaitEnd(transport);

        BuildJob job = seen.get();
        assertEquals("team/app:1.2", job.docker().imageTag());
        assertEquals("docker/Dockerfile", job.docker().dockerfile());
        assertNull(job.command(), "a container build has no shell command to send");
        List<DecodedFrame> frames = frames(transport);
        assertEquals(MsgType.BUILD_LOG_CHUNK, frames.get(0).type());
        assertEquals(MsgType.BUILD_END, frames.get(1).type());
        assertEquals(0, CODEC.body(frames.get(1), BuildEnd.class).exitCode());
        commands.shutdownNow();
    }

    @Test
    void aPushInTheFrameBecomesTheJobsPushHalf() throws Exception {
        RecordingWebSocket transport = new RecordingWebSocket();
        ExecutorService commands = Executors.newVirtualThreadPerTaskExecutor();
        AtomicReference<BuildJob> seen = new AtomicReference<>();
        AgentBuildWorker worker = new AgentBuildWorker(
                new BuildDaemon() {
                    @Override
                    public BuildOutcome run(BuildJob job, Output output, BooleanSupplier cancelled) {
                        seen.set(job);
                        return BuildOutcome.exited(0, SHA);
                    }

                    @Override
                    public boolean supportsDocker() {
                        return true;
                    }
                },
                commands,
                new AgentFrameSender(() -> transport, () -> true));

        DockerBuildOpen open = new DockerBuildOpen(
                "r-push",
                CONFIG_ID,
                1,
                "https://git.example.com/t/a.git",
                "main",
                null,
                "Dockerfile",
                "registry.example.com/team/app:1.2",
                60_000,
                "registry.example.com",
                new DockerPullAuth("robot", "push-token"));
        worker.openDocker(open);
        awaitEnd(transport);

        BuildJob.DockerBuild spec = seen.get().docker();
        assertEquals("registry.example.com", spec.pushRegistryHost());
        assertEquals("robot", spec.pushUsername());
        assertEquals("push-token", spec.pushSecret());
        commands.shutdownNow();
    }

    @Test
    void aRunnerWithoutAnEngineAnswersDockerUnavailableWithoutClaimingTheSlot() throws Exception {
        RecordingWebSocket transport = new RecordingWebSocket();
        ExecutorService commands = Executors.newVirtualThreadPerTaskExecutor();
        AtomicBoolean called = new AtomicBoolean();
        AgentBuildWorker worker = new AgentBuildWorker(
                (job, output, cancelled) -> {
                    called.set(true);
                    return BuildOutcome.exited(0, SHA);
                },
                commands,
                new AgentFrameSender(() -> transport, () -> true));

        worker.openDocker(dockerOpen("r-no-engine"));
        awaitEnd(transport);

        assertEquals(
                "DOCKER_UNAVAILABLE",
                CODEC.body(frames(transport).get(0), BuildEnd.class).failed());
        assertTrue(!called.get(), "the daemon is not asked to run a build the machine cannot do");
        commands.shutdownNow();
    }
}
