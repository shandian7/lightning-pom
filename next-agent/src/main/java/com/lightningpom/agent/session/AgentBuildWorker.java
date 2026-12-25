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

import com.lightningpom.core.build.BuildFailedException;
import com.lightningpom.core.build.BuildJob;
import com.lightningpom.core.build.BuildOutcome;
import com.lightningpom.core.build.SvnBuildJob;
import com.lightningpom.core.build.SvnInfoJob;
import com.lightningpom.core.port.BuildDaemon;
import com.lightningpom.protocol.BuildAuth;
import com.lightningpom.protocol.BuildCancel;
import com.lightningpom.protocol.BuildEnd;
import com.lightningpom.protocol.BuildLogChunk;
import com.lightningpom.protocol.BuildLogStream;
import com.lightningpom.protocol.BuildOpen;
import com.lightningpom.protocol.DockerBuildOpen;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.StageActivityEntry;
import com.lightningpom.protocol.StageActivityKind;
import com.lightningpom.protocol.StageExitAck;
import com.lightningpom.protocol.StageExitResult;
import com.lightningpom.protocol.SvnBuildOpen;
import com.lightningpom.protocol.SvnInfoRequest;
import com.lightningpom.protocol.SvnInfoResult;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * The runner half of the build frames: answers one BUILD_OPEN off the socket thread, on the same
 * virtual-thread executor the commands use, and turns one long task into the chunk stream and the single
 * end frame the control plane reads.
 *
 * <p>The slot is the docker worker's shape with the same reason: one build per machine, registered on the
 * reader thread before the long task is submitted so two OPENs cannot both pass the check, and a second
 * OPEN is answered with END(failed=BUSY) rather than queued - a queued build is not the one the operator
 * asked for.
 *
 * <p>The log budget is the exec registry's ceiling moved to the sender: eight mebibytes of accepted output
 * per build. Past it the chunks stop and the end frame says {@code logTruncated}, so a runaway command
 * cannot grow the session's send queue without limit and the operator still reads everything the platform
 * accepted plus the one fact that the rest is not coming.
 */
final class AgentBuildWorker {

    private static final System.Logger LOG = System.getLogger("lightningpom.agent.session");

    /** Eight mebibytes of accepted output per build; the byte bound is the real ceiling. */
    static final long MAX_LOG_BYTES = 8L * 1024 * 1024;

    private final BuildDaemon daemon;
    private final ExecutorService commands;
    private final AgentFrameSender sender;

    /** The one build this runner may run; registered before its long task is submitted. */
    private final AtomicReference<ActiveBuild> active = new AtomicReference<>();

    /** Set before the executor is stopped; no frame may be sent after the session is over. */
    private volatile boolean closing;

    AgentBuildWorker(BuildDaemon daemon, ExecutorService commands, AgentFrameSender sender) {
        this.daemon = daemon;
        this.commands = commands;
        this.sender = sender;
    }

    /** Opens one build; a second open while one is running is answered with BUSY, not queued. */
    void open(BuildOpen open) {
        if (closing) {
            return;
        }
        if (daemon == null) {
            end(open.requestId(), null, "GIT_UNAVAILABLE", false, null, false);
            return;
        }
        ActiveBuild build = claim(open.requestId());
        if (build == null) {
            return;
        }
        commands.submit(() -> run(open, build));
    }

    /**
     * The container sibling. The slot is the same one: one build per machine whichever kind it is, so a shell
     * build holding it and a container build arriving answer BUSY rather than sharing the machine, the CPU and
     * the log budget. A runner whose engine never answered says so instead of failing inside the engine.
     */
    void openDocker(DockerBuildOpen open) {
        if (closing) {
            return;
        }
        if (daemon == null || !daemon.supportsDocker()) {
            end(open.requestId(), null, "DOCKER_UNAVAILABLE", false, null, false);
            return;
        }
        ActiveBuild build = claim(open.requestId());
        if (build == null) {
            return;
        }
        commands.submit(() -> runDocker(open, build));
    }

    /**
     * The SVN sibling. The same one-build slot: a git build holding it and an SVN build arriving answer BUSY,
     * because the workspace, CPU and log budget are the machine's, not the protocol's.
     */
    void openSvn(SvnBuildOpen open) {
        if (closing) {
            return;
        }
        if (daemon == null || !daemon.supportsSvn()) {
            end(open.requestId(), null, "SVN_UNAVAILABLE", false, null, false);
            return;
        }
        ActiveBuild build = claim(open.requestId());
        if (build == null) {
            return;
        }
        commands.submit(() -> runSvn(open, build));
    }

    /**
     * The revision poll. It takes no build slot and opens no workspace: the answer is one number the
     * control plane compares before it decides to start a run, so a timer's poll must not look like a build to
     * this machine - or to the operator reading the run history.
     */
    void info(SvnInfoRequest request) {
        if (closing) {
            return;
        }
        if (daemon == null || !daemon.supportsSvn()) {
            sendInfo(SvnInfoResult.failed(request.requestId(), "SVN_UNAVAILABLE"));
            return;
        }
        commands.submit(() -> runInfo(request));
    }

    private void runInfo(SvnInfoRequest request) {
        SvnInfoResult result;
        try {
            String revision = daemon.svnRevision(new SvnInfoJob(
                    request.repositoryUrl(),
                    request.revision(),
                    request.auth() == null ? null : request.auth().username(),
                    request.auth() == null ? null : request.auth().password(),
                    request.auth() == null ? null : request.auth().privateKey(),
                    request.trustAnchor(),
                    request.timeoutMillis()));
            result = SvnInfoResult.answered(request.requestId(), revision);
        } catch (BuildFailedException e) {
            result = SvnInfoResult.failed(request.requestId(), e.reason());
        } catch (RuntimeException e) {
            LOG.log(
                    System.Logger.Level.WARNING,
                    "svn poll " + request.requestId() + " failed inside the runner: "
                            + e.getClass().getSimpleName());
            result = SvnInfoResult.failed(request.requestId(), "RUNNER_ERROR");
        }
        sendInfo(result);
    }

    private void sendInfo(SvnInfoResult result) {
        if (closing) {
            return;
        }
        try {
            sender.send(MsgType.SVN_INFO_RESULT, result);
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.DEBUG, () -> "could not send the answer to svn poll " + result.requestId());
        }
    }

    /**
     * Takes the one slot, or answers the second open with BUSY. Answers false by returning null after the end
     * frame, because the caller has nothing left to submit.
     */
    private ActiveBuild claim(String requestId) {
        ActiveBuild build = new ActiveBuild(requestId);
        if (!active.compareAndSet(null, build)) {
            end(requestId, null, "BUSY", false, null, false);
            return null;
        }
        if (closing) {
            active.compareAndSet(build, null);
            build.cancelled.set(true);
            return null;
        }
        return build;
    }

    /**
     * What this worker is running, in the shape the activity report takes. The build run id is the request id
     * of the open frame; the cancellation identity is present only after a stop frame arrived, because that
     * frame is the only place a runner ever learns the pipeline run, stage run, attempt and token.
     */
    StageActivityEntry activity() {
        ActiveBuild build = active.get();
        if (build == null) {
            return null;
        }
        BuildCancel stop = build.cancel;
        return stop == null
                ? StageActivityEntry.of(StageActivityKind.BUILD, build.requestId)
                : new StageActivityEntry(
                        StageActivityKind.BUILD,
                        build.requestId,
                        stop.runId(),
                        stop.stageRunId(),
                        stop.attempt(),
                        stop.ackToken());
    }

    /** A cancel names a build; stopping one that already ended is not an error. */
    void cancel(BuildCancel cancel) {
        ActiveBuild build = active.get();
        if (build != null && build.requestId.equals(cancel.requestId())) {
            build.cancel = cancel;
            build.cancelled.set(true);
        } else if (cancel.ackRequired()) {
            acknowledge(cancel, null, null, true, StageExitResult.ALREADY_EXITED);
        }
    }

    private void acknowledge(
            BuildCancel cancel, Integer exitCode, String failed, boolean descendantsExited, StageExitResult forced) {
        if (cancel == null || !cancel.ackRequired() || closing) {
            return;
        }
        StageExitResult result = forced != null
                ? forced
                : descendantsExited
                        ? (failed == null || "CANCELLED".equals(failed)
                                ? StageExitResult.EXITED
                                : StageExitResult.ALREADY_EXITED)
                        : StageExitResult.TIMEOUT;
        try {
            sender.send(
                    MsgType.STAGE_EXIT_ACK,
                    new StageExitAck(
                            cancel.runId(),
                            cancel.stageRunId(),
                            cancel.attempt(),
                            cancel.ackToken(),
                            exitCode,
                            null,
                            null,
                            descendantsExited,
                            result));
        } catch (RuntimeException e) {
            // The acknowledgement could not be sent, so the platform will not hear that the tree is gone and
            // will close the cancellation as a timeout. That is the designed failure, but it is worth saying
            // out loud: a silent debug line here would leave the operator with a stuck cancellation and no
            // reason for it.
            LOG.log(System.Logger.Level.WARNING, "could not acknowledge build cancellation " + cancel.requestId(), e);
        }
    }

    /** Ends the build an ended session owned; no end frame is sent on a socket that is gone. */
    void sessionEnded() {
        ActiveBuild build = active.getAndSet(null);
        if (build != null) {
            build.sessionGone = true;
            build.ended = true;
            build.cancelled.set(true);
        }
    }

    void close() {
        closing = true;
        sessionEnded();
    }

    private void run(BuildOpen open, ActiveBuild build) {
        if (abandoned(build)) {
            return;
        }
        BuildJob job = new BuildJob(
                open.configId(),
                open.buildNo(),
                open.repositoryUrl(),
                open.branch(),
                username(open.auth()),
                password(open.auth()),
                privateKey(open.auth()),
                open.buildCommand(),
                open.timeoutMillis(),
                open.expectedCommit(),
                open.artifactPaths(),
                open.retentionDays());
        complete(
                open.requestId(),
                build,
                () -> daemon.run(job, (stream, text) -> emit(build, stream, text), build.cancelled::get));
    }

    /** True when the session is closing or the build already ended; the slot is released without a frame. */
    private boolean abandoned(ActiveBuild build) {
        if (closing || build.ended) {
            active.compareAndSet(build, null);
            return true;
        }
        return false;
    }

    private static String username(BuildAuth auth) {
        return auth == null ? null : auth.username();
    }

    private static String password(BuildAuth auth) {
        return auth == null ? null : auth.password();
    }

    private static String privateKey(BuildAuth auth) {
        return auth == null ? null : auth.privateKey();
    }

    /** The SVN build: the same workspace and shell, with the svn client instead of git clone. */
    private void runSvn(SvnBuildOpen open, ActiveBuild build) {
        if (abandoned(build)) {
            return;
        }
        SvnBuildJob job = new SvnBuildJob(
                open.configId(),
                open.buildNo(),
                open.repositoryUrl(),
                open.revision(),
                username(open.auth()),
                password(open.auth()),
                privateKey(open.auth()),
                open.buildCommand(),
                open.timeoutMillis(),
                open.expectedRevision(),
                open.artifactPaths(),
                open.retentionDays(),
                open.depth(),
                open.trustAnchor());
        complete(
                open.requestId(),
                build,
                () -> daemon.runSvn(job, (stream, text) -> emit(build, stream, text), build.cancelled::get));
    }

    /** The container build: the same clone, the same workspace, the engine instead of the shell. */
    private void runDocker(DockerBuildOpen open, ActiveBuild build) {
        if (abandoned(build)) {
            return;
        }
        BuildJob job = new BuildJob(
                open.configId(),
                open.buildNo(),
                open.repositoryUrl(),
                open.branch(),
                username(open.auth()),
                password(open.auth()),
                privateKey(open.auth()),
                null,
                new BuildJob.DockerBuild(
                        open.dockerfile(),
                        open.imageTag(),
                        open.pushRegistryHost(),
                        open.pushAuth() == null ? null : open.pushAuth().username(),
                        open.pushAuth() == null ? null : open.pushAuth().secret()),
                open.timeoutMillis(),
                open.expectedCommit(),
                open.artifactPaths(),
                open.retentionDays());
        complete(
                open.requestId(),
                build,
                () -> daemon.run(job, (stream, text) -> emit(build, stream, text), build.cancelled::get));
    }

    /** Runs one task to its one terminal, whatever kind it was, and releases the slot before the end frame. */
    private void complete(String requestId, ActiveBuild build, Supplier<BuildOutcome> task) {
        BuildOutcome outcome = null;
        String failed = null;
        boolean descendantsExited = true;
        String commitSha = null;
        String sourceRevision = null;
        try {
            outcome = task.get();
        } catch (BuildFailedException e) {
            failed = e.reason();
            descendantsExited = e.descendantsExited();
            commitSha = e.commitSha();
            LOG.log(System.Logger.Level.WARNING, "build " + requestId + " ended: " + e.reason());
        } catch (RuntimeException e) {
            failed = "RUNNER_ERROR";
            LOG.log(
                    System.Logger.Level.WARNING,
                    "build " + requestId + " failed inside the runner: "
                            + e.getClass().getSimpleName());
        } finally {
            build.ended = true;
            active.compareAndSet(build, null);
        }
        acknowledge(
                build.cancel,
                outcome == null ? null : outcome.exitCode(),
                failed,
                descendantsExited,
                build.cancel != null && !descendantsExited ? StageExitResult.TIMEOUT : null);
        if (!closing && !build.sendFailed && !build.sessionGone) {
            if (outcome != null) {
                end(
                        requestId,
                        outcome.exitCode(),
                        null,
                        build.truncated,
                        outcome.commitSha(),
                        outcome.sourceRevision(),
                        outcome.skipped());
            } else {
                end(requestId, null, failed, build.truncated, commitSha, sourceRevision, false);
            }
        }
    }

    /**
     * Splits one output slice at the chunk ceiling, never between the halves of a surrogate pair, and
     * numbers the pieces from one across both streams. Past the log budget the chunks stop and the end
     * frame carries the truncation; the daemon keeps running because the command's outcome still matters.
     */
    private void emit(ActiveBuild build, BuildLogStream stream, String text) {
        int start = 0;
        while (start < text.length()) {
            if (closing || build.ended || build.cancelled.get() || build.sendFailed) {
                return;
            }
            int end = Math.min(start + BuildLogChunk.MAX_TEXT_CHARS, text.length());
            if (end < text.length() && Character.isLowSurrogate(text.charAt(end))) {
                end--;
            }
            String part = text.substring(start, end);
            start = end;
            if (part.isEmpty()) {
                continue;
            }
            // Both of the command's pipes call this, so the budget is claimed atomically: two threads
            // reading and writing a plain long would each see room for their own chunk and the accepted
            // output could pass the ceiling by however much they overlapped.
            if (build.bytes.addAndGet(utf8Length(part)) > MAX_LOG_BYTES) {
                build.truncated = true;
                return;
            }
            try {
                sender.send(
                        MsgType.BUILD_LOG_CHUNK,
                        new BuildLogChunk(build.requestId, build.sequence.incrementAndGet(), stream, part));
            } catch (RuntimeException e) {
                build.sendFailed = true;
                throw e;
            }
        }
    }

    private void end(
            String requestId, Integer exitCode, String failed, boolean truncated, String commitSha, boolean skipped) {
        end(requestId, exitCode, failed, truncated, commitSha, null, skipped);
    }

    private void end(
            String requestId,
            Integer exitCode,
            String failed,
            boolean truncated,
            String commitSha,
            String sourceRevision,
            boolean skipped) {
        if (closing) {
            return;
        }
        try {
            sender.send(
                    MsgType.BUILD_END,
                    new BuildEnd(requestId, exitCode, failed, truncated, commitSha, sourceRevision, skipped));
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.DEBUG, () -> "could not send the end of build " + requestId);
        }
    }

    /** Counts without allocating: the reader thread pays this per chunk, the same lesson the exec registry learned. */
    private static int utf8Length(String text) {
        int bytes = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c <= 0x7F) {
                bytes += 1;
            } else if (c <= 0x7FF) {
                bytes += 2;
            } else if (Character.isHighSurrogate(c)) {
                bytes += 4;
                i++;
            } else {
                bytes += 3;
            }
        }
        return bytes;
    }

    /** One live build: the cancel flag the daemon polls, the chunk counter and the send state. */
    private static final class ActiveBuild {

        private final String requestId;
        private volatile BuildCancel cancel;
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private final AtomicLong sequence = new AtomicLong();
        private final AtomicLong bytes = new AtomicLong();
        private volatile boolean truncated;
        private volatile boolean ended;
        private volatile boolean sendFailed;
        private volatile boolean sessionGone;

        ActiveBuild(String requestId) {
            this.requestId = requestId;
        }
    }
}
