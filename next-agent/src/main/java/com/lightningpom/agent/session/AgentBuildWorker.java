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
import com.lightningpom.core.port.BuildDaemon;
import com.lightningpom.protocol.BuildCancel;
import com.lightningpom.protocol.BuildLogStream;
import com.lightningpom.protocol.BuildOpen;
import com.lightningpom.protocol.DockerBuildOpen;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.StageActivityEntry;
import com.lightningpom.protocol.StageActivityKind;
import com.lightningpom.protocol.StageExitResult;
import com.lightningpom.protocol.SvnBuildOpen;
import com.lightningpom.protocol.SvnInfoRequest;
import com.lightningpom.protocol.SvnInfoResult;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicReference;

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
    private final AtomicReference<ActiveBuildState> active = new AtomicReference<>();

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
            unavailable(open.requestId(), "GIT_UNAVAILABLE");
            return;
        }
        ActiveBuildState build = claim(open.requestId());
        if (build == null) {
            return;
        }
        commands.execute(() -> run(open, build));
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
            unavailable(open.requestId(), "DOCKER_UNAVAILABLE");
            return;
        }
        ActiveBuildState build = claim(open.requestId());
        if (build == null) {
            return;
        }
        commands.execute(() -> runDocker(open, build));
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
            unavailable(open.requestId(), "SVN_UNAVAILABLE");
            return;
        }
        ActiveBuildState build = claim(open.requestId());
        if (build == null) {
            return;
        }
        commands.execute(() -> runSvn(open, build));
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
        commands.execute(() -> runInfo(request));
    }

    private void runInfo(SvnInfoRequest request) {
        SvnInfoResult result;
        try {
            String revision = daemon.svnRevision(BuildJobFactory.info(request));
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
    private ActiveBuildState claim(String requestId) {
        ActiveBuildState build = new ActiveBuildState(requestId);
        if (!active.compareAndSet(null, build)) {
            unavailable(requestId, "BUSY");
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
        ActiveBuildState build = active.get();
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
        ActiveBuildState build = active.get();
        if (build != null && build.requestId.equals(cancel.requestId())) {
            build.cancel = cancel;
            build.cancelled.set(true);
        } else if (cancel.ackRequired()) {
            BuildRunCompletion.acknowledge(
                    sender, () -> closing, cancel, null, null, true, StageExitResult.ALREADY_EXITED);
        }
    }

    /** Ends the build an ended session owned; no end frame is sent on a socket that is gone. */
    void sessionEnded() {
        ActiveBuildState build = active.getAndSet(null);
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

    private void unavailable(String requestId, String reason) {
        BuildRunCompletion.end(sender, () -> closing, requestId, null, reason, false, null, false);
    }

    private void run(BuildOpen open, ActiveBuildState build) {
        if (abandoned(build)) {
            return;
        }
        BuildRunCompletion.complete(
                sender,
                () -> closing,
                open.requestId(),
                build,
                () -> daemon.run(
                        BuildJobFactory.git(open), (stream, text) -> emit(build, stream, text), build.cancelled::get),
                () -> active.compareAndSet(build, null));
    }

    /** True when the session is closing or the build already ended; the slot is released without a frame. */
    private boolean abandoned(ActiveBuildState build) {
        if (closing || build.ended) {
            active.compareAndSet(build, null);
            return true;
        }
        return false;
    }

    /** The SVN build: the same workspace and shell, with the svn client instead of git clone. */
    private void runSvn(SvnBuildOpen open, ActiveBuildState build) {
        if (abandoned(build)) {
            return;
        }
        BuildRunCompletion.complete(
                sender,
                () -> closing,
                open.requestId(),
                build,
                () -> daemon.runSvn(
                        BuildJobFactory.svn(open), (stream, text) -> emit(build, stream, text), build.cancelled::get),
                () -> active.compareAndSet(build, null));
    }

    /** The container build: the same clone, the same workspace, the engine instead of the shell. */
    private void runDocker(DockerBuildOpen open, ActiveBuildState build) {
        if (abandoned(build)) {
            return;
        }
        BuildRunCompletion.complete(
                sender,
                () -> closing,
                open.requestId(),
                build,
                () -> daemon.run(
                        BuildJobFactory.docker(open),
                        (stream, text) -> emit(build, stream, text),
                        build.cancelled::get),
                () -> active.compareAndSet(build, null));
    }

    private void emit(ActiveBuildState build, BuildLogStream stream, String text) {
        BuildFrameEmitter.emit(sender, build, stream, text, MAX_LOG_BYTES, () -> closing);
    }
}
