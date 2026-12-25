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

import com.github.dockerjava.api.exception.BadRequestException;
import com.github.dockerjava.api.exception.ConflictException;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.exception.UnauthorizedException;
import com.lightningpom.core.docker.DockerRegistryCredentials;
import com.lightningpom.core.port.DockerDaemon;
import com.lightningpom.protocol.DockerActionRequest;
import com.lightningpom.protocol.DockerActionResult;
import com.lightningpom.protocol.DockerContainersResult;
import com.lightningpom.protocol.DockerExecCancel;
import com.lightningpom.protocol.DockerExecClose;
import com.lightningpom.protocol.DockerExecExit;
import com.lightningpom.protocol.DockerExecInput;
import com.lightningpom.protocol.DockerExecOpen;
import com.lightningpom.protocol.DockerExecOutput;
import com.lightningpom.protocol.DockerFailure;
import com.lightningpom.protocol.DockerImageRemoveRequest;
import com.lightningpom.protocol.DockerImageRemoveResult;
import com.lightningpom.protocol.DockerImagesResult;
import com.lightningpom.protocol.DockerListRequest;
import com.lightningpom.protocol.DockerLogCancel;
import com.lightningpom.protocol.DockerLogClose;
import com.lightningpom.protocol.DockerLogCloseReason;
import com.lightningpom.protocol.DockerLogOpen;
import com.lightningpom.protocol.DockerNetworksResult;
import com.lightningpom.protocol.DockerPullCancel;
import com.lightningpom.protocol.DockerPullProgress;
import com.lightningpom.protocol.DockerPullRequest;
import com.lightningpom.protocol.DockerPullResult;
import com.lightningpom.protocol.DockerVolumesResult;
import com.lightningpom.protocol.MsgType;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The agent half of the Docker frames: answers every request off the socket thread, on the same virtual-thread
 * executor the commands use, and turns one engine failure into the small vocabulary the control plane stores in
 * {@code reason=}.
 *
 * <p>The executor is what keeps a slow engine socket from holding the session's reader: heartbeats and every other
 * frame would queue behind it, and a session that misses its heartbeat is a session the control plane tears down -
 * taking the machine's transfers and commands with it.
 *
 * <p>An engine failure is a failure frame, never an ERROR frame: the control plane refuses ERROR on the agent
 * endpoint, and a listing that failed is not a protocol violation. The failure reason is a code because the
 * adapter's message can name {@code DOCKER_HOST}, which may carry credentials, and this frame becomes an
 * operator-facing body.
 */
final class AgentDockerWorker {

    private static final System.Logger LOG = System.getLogger("lightningpom.agent.session");

    private final DockerDaemon docker;
    private final ExecutorService commands;
    private final AgentFrameSender sender;

    /**
     * Pulls the control plane has asked to stop, by its request id. The flag is polled by the engine callback's
     * own thread; keeping the map here rather than in the daemon means a cancel that arrives between "frame sent"
     * and "callback created" is still seen, because the flag exists before the request is submitted.
     */
    private final Map<String, AtomicBoolean> pullCancels = new ConcurrentHashMap<>();

    /**
     * The one log stream this agent may follow. The limit is one per machine: the session serializes sends,
     * and a log drawer nobody reads would otherwise spend the channel a heartbeat needs. The stream is
     * registered before its long task is submitted, so a second OPEN arriving immediately after the first sees
     * the first one even before the engine has answered.
     */
    private final AtomicReference<ActiveLog> activeLog = new AtomicReference<>();

    /**
     * The one interactive exec this agent may run. It is a second slot, not a share of the log slot: a log
     * drawer and an exec terminal are independent conversations, and the log cap exists for the send channel,
     * which both already serialize on. Like the log slot, the registration happens before the long task is
     * submitted, so two OPENs cannot both pass the check.
     */
    private final AtomicReference<ActiveExec> activeExec = new AtomicReference<>();

    /** Set before the command executor is stopped; no frame may be sent after the session is over. */
    private volatile boolean closing;

    AgentDockerWorker(DockerDaemon docker, ExecutorService commands, AgentFrameSender sender) {
        this.docker = docker;
        this.commands = commands;
        this.sender = sender;
    }

    /** Answers one Docker listing, including the answer that there is nothing to ask. */
    void list(DockerListRequest request) {
        commands.submit(() -> answerList(request));
    }

    void action(DockerActionRequest request) {
        commands.submit(() -> act(request));
    }

    void pull(DockerPullRequest request) {
        commands.submit(() -> pullImage(request));
    }

    /** A cancellation names a transfer that may already be gone; stopping something absent is not an error. */
    void cancel(DockerPullCancel cancel) {
        AtomicBoolean flag = pullCancels.get(cancel.requestId());
        if (flag != null) {
            // A pull that already finished is not here, and "stop something that is not running" is not an
            // error: the answer it was going to send is already on its way or already lost with the waiter.
            flag.set(true);
        }
    }

    void removeImage(DockerImageRemoveRequest request) {
        commands.submit(() -> remove(request));
    }

    /**
     * Opens one container log stream. A second open while one is running is answered with a BUSY failure rather
     * than queued: the cap is per agent, and a queued stream would start only after the first ends, which is not
     * what the operator asked for. The registration happens here, on the reader thread, before the long task is
     * submitted, so two OPENs cannot both pass the check.
     */
    void openLog(DockerLogOpen open) {
        if (closing) {
            return;
        }
        if (docker == null) {
            reject(open.requestId(), NO_ENGINE);
            return;
        }
        ActiveLog stream = new ActiveLog(open.requestId());
        if (!activeLog.compareAndSet(null, stream)) {
            reject(open.requestId(), BUSY);
            return;
        }
        if (closing) {
            // close() raced the registration and cleared the field before this stream was visible to it. The
            // session is over, so there is no one to answer; hand the slot back and let the task end.
            activeLog.compareAndSet(stream, null);
            stream.cancelled.set(true);
            return;
        }
        commands.submit(() -> streamLogs(open, stream));
    }

    /** A cancel names a stream; stopping one that already ended is not an error. */
    void cancelLog(DockerLogCancel cancel) {
        ActiveLog stream = activeLog.get();
        if (stream != null && stream.requestId.equals(cancel.requestId())) {
            stream.cancelled.set(true);
        }
    }

    /**
     * Opens one interactive exec, with the same capacity rule as a log stream: a second open gets BUSY instead
     * of waiting for the first, because a queued terminal is not the one the operator asked for. The slot is
     * registered on the reader thread before the long engine task is submitted, so two OPENs cannot both pass.
     */
    void openExec(DockerExecOpen open) {
        if (closing) {
            return;
        }
        if (docker == null) {
            reject(open.requestId(), NO_ENGINE);
            return;
        }
        ActiveExec exec = new ActiveExec(open.requestId());
        if (!activeExec.compareAndSet(null, exec)) {
            reject(open.requestId(), BUSY);
            return;
        }
        if (closing) {
            // close() raced the registration and cleared the field before this session was visible to it.
            activeExec.compareAndSet(exec, null);
            exec.cancelled.set(true);
            return;
        }
        commands.submit(() -> runExec(open, exec));
    }

    /**
     * Queues one stdin write for the session's own pump. The reader thread deliberately does not write to the
     * engine's pipe: a process that stopped reading would park the socket reader and with it every heartbeat.
     * The queue is what keeps keystrokes in order while the pump may be blocked.
     *
     * <p>The queue is bounded the way the output side is: a process that never reads, or a control plane
     * that keeps writing, would otherwise park nothing and grow this queue until the agent's heap answers
     * for it. Past the count or the byte budget the session is ended the way a slow output consumer's is -
     * an explicit failure rather than a silent drop, so the operator sees why typing stopped working.
     */
    void inputExec(DockerExecInput input) {
        ActiveExec exec = activeExec.get();
        if (exec == null || !exec.requestId.equals(input.requestId()) || exec.stdinClosed) {
            return;
        }
        StdinCommand command = StdinCommand.input(input.text());
        if (!exec.offerStdin(command)) {
            exec.stdinFailure = new StdinBudgetExhaustedException();
            stopExec(exec);
        }
    }

    /**
     * Typed so {@code dockerFailure} answers it as its own code instead of the engine-unavailable default -
     * the engine is fine here; it is the queue that never drained. Capacity, not a failure: the caller's
     * next step is the same one SLOW_CONSUMER's is.
     */
    private static final class StdinBudgetExhaustedException extends RuntimeException {

        private StdinBudgetExhaustedException() {
            super("the exec session's stdin budget (" + ActiveExec.STDIN_MAX_ITEMS + " writes, "
                    + ActiveExec.STDIN_MAX_BYTES + " bytes queued) is exhausted; ending the session");
        }
    }

    /** Ends stdin, in queue order after any input already typed; the process itself keeps running. */
    void closeExec(DockerExecClose close) {
        ActiveExec exec = activeExec.get();
        if (exec == null || !exec.requestId.equals(close.requestId())) {
            return;
        }
        exec.stdinClosed = true;
        exec.stdin.offer(StdinCommand.end());
    }

    /** Stops one session; cancelling one that already ended is not an error. */
    void cancelExec(DockerExecCancel cancel) {
        ActiveExec exec = activeExec.get();
        if (exec != null && exec.requestId.equals(cancel.requestId())) {
            stopExec(exec);
        }
    }

    /**
     * Ends the exec an ended session owned, without ending this dispatcher. No EXIT frame is sent: the socket
     * that opened the request is gone, and the replacement session never heard of the request id.
     */
    void sessionEnded() {
        ActiveLog stream = activeLog.getAndSet(null);
        if (stream != null) {
            stream.ended = true;
            stream.cancelled.set(true);
        }
        ActiveExec exec = activeExec.getAndSet(null);
        if (exec != null) {
            // No exit frame: the socket this request belonged to is gone, and the replacement session never
            // heard of the request id.
            exec.ended = true;
            stopExec(exec);
        }
    }

    /**
     * Ends every log stream and exec session and refuses new ones. Called before the command executor is shut
     * down: the flag makes the engine callbacks close while the transport still exists, instead of an interrupt
     * leaving a daemon thread reading a stream whose frames can no longer be sent.
     */
    void close() {
        closing = true;
        sessionEnded();
    }

    private void answerList(DockerListRequest request) {
        if (docker == null) {
            sender.send(MsgType.DOCKER_FAILED, new DockerFailure(request.requestId(), NO_ENGINE));
            return;
        }
        try {
            switch (request.resource()) {
                case CONTAINERS -> {
                    AgentFrameCap.Capped<DockerContainersResult.Container> capped =
                            AgentFrameCap.capped(docker.containers());
                    sender.send(
                            MsgType.DOCKER_CONTAINERS_RESULT,
                            new DockerContainersResult(request.requestId(), capped.items(), capped.truncated()));
                }
                case IMAGES -> {
                    AgentFrameCap.Capped<DockerImagesResult.Image> capped = AgentFrameCap.capped(docker.images());
                    sender.send(
                            MsgType.DOCKER_IMAGES_RESULT,
                            new DockerImagesResult(request.requestId(), capped.items(), capped.truncated()));
                }
                case NETWORKS -> {
                    AgentFrameCap.Capped<DockerNetworksResult.Network> capped = AgentFrameCap.capped(docker.networks());
                    sender.send(
                            MsgType.DOCKER_NETWORKS_RESULT,
                            new DockerNetworksResult(request.requestId(), capped.items(), capped.truncated()));
                }
                case VOLUMES -> {
                    AgentFrameCap.Capped<DockerVolumesResult.Volume> capped = AgentFrameCap.capped(docker.volumes());
                    sender.send(
                            MsgType.DOCKER_VOLUMES_RESULT,
                            new DockerVolumesResult(request.requestId(), capped.items(), capped.truncated()));
                }
            }
        } catch (RuntimeException e) {
            sender.send(MsgType.DOCKER_FAILED, dockerFailure(request.requestId(), e));
        }
    }

    /** Carries out one container action and answers with the request id, or with the one failure sentence. */
    private void act(DockerActionRequest request) {
        if (docker == null) {
            sender.send(MsgType.DOCKER_FAILED, new DockerFailure(request.requestId(), NO_ENGINE));
            return;
        }
        try {
            docker.perform(request.action(), request.containerId(), request.force());
            sender.send(
                    MsgType.DOCKER_ACTION_RESULT,
                    new DockerActionResult(request.requestId(), request.action(), request.containerId()));
        } catch (RuntimeException e) {
            sender.send(MsgType.DOCKER_FAILED, dockerFailure(request.requestId(), e));
        }
    }

    /**
     * Pulls one image, reporting each throttled tick as its own frame. Progress is advisory: a tick that
     * cannot be sent is swallowed so a broken progress bar cannot abort a download that is still working.
     */
    private void pullImage(DockerPullRequest request) {
        if (docker == null) {
            sender.send(MsgType.DOCKER_FAILED, new DockerFailure(request.requestId(), NO_ENGINE));
            return;
        }
        AtomicBoolean cancelled = new AtomicBoolean(false);
        pullCancels.put(request.requestId(), cancelled);
        try {
            var auth = request.auth();
            docker.pullImage(
                    request.image(),
                    request.registryHost(),
                    auth == null ? null : new DockerRegistryCredentials(auth.username(), auth.secret()),
                    tick -> sender.sendQuietly(
                            MsgType.DOCKER_PULL_PROGRESS,
                            new DockerPullProgress(request.requestId(), tick.status(), tick.current(), tick.total())),
                    cancelled::get);
            sender.send(MsgType.DOCKER_PULL_RESULT, new DockerPullResult(request.requestId(), request.image()));
        } catch (RuntimeException e) {
            sender.send(MsgType.DOCKER_FAILED, dockerFailure(request.requestId(), e));
        } finally {
            pullCancels.remove(request.requestId());
        }
    }

    /**
     * Runs one stream to its end off the socket thread. The engine call blocks for as long as the operator keeps
     * the drawer open; the command executor is one virtual thread per task, so this does not delay a heartbeat.
     *
     * <p>A cancel is answered with {@link DockerLogCloseReason#CANCELLED}, not with a failure frame: the control
     * plane asked for it, and an engine that reports the closed connection as an error is describing the close we
     * just performed. A real engine failure while the stream was live still travels as DOCKER_FAILED.
     */
    private void streamLogs(DockerLogOpen open, ActiveLog stream) {
        if (closing || stream.ended) {
            // The session ended between registration and this task starting. Opening the engine stream now would
            // spend a socket to feed nobody; the slot is already gone from activeLog.
            activeLog.compareAndSet(stream, null);
            return;
        }
        try {
            docker.logs(
                    open.containerId(),
                    open.tail(),
                    open.follow(),
                    chunk -> emit(open.requestId(), stream, chunk.text()),
                    stream.cancelled::get);
            endLog(open.requestId(), stream, stream.cancelled.get());
        } catch (RuntimeException e) {
            if (stream.cancelled.get() || closing) {
                endLog(open.requestId(), stream, true);
            } else if (!stream.sendFailed && !stream.ended) {
                sender.send(MsgType.DOCKER_FAILED, dockerFailure(open.requestId(), e));
            }
        } finally {
            activeLog.compareAndSet(stream, null);
        }
    }

    private void emit(String requestId, ActiveLog stream, String text) {
        LogChunkSplitter.emit(
                sender,
                MsgType.DOCKER_LOG_CHUNK,
                requestId,
                stream.sequence,
                text,
                () -> closing || stream.ended || stream.cancelled.get(),
                () -> stream.sendFailed = true);
    }

    /** Sends the one frame that ends a stream, unless the session is gone or the send path already failed. */
    private void endLog(String requestId, ActiveLog stream, boolean cancelled) {
        if (closing || stream.sendFailed || stream.ended) {
            return;
        }
        try {
            sender.send(
                    MsgType.DOCKER_LOG_CLOSE,
                    new DockerLogClose(
                            requestId, cancelled ? DockerLogCloseReason.CANCELLED : DockerLogCloseReason.COMPLETED));
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.DEBUG, () -> "could not send the close of log stream " + requestId);
        }
    }

    /**
     * Runs one exec to its end off the socket thread. The engine call blocks for as long as the process runs;
     * a virtual thread per task means a terminal waiting for input does not delay a heartbeat.
     *
     * <p>Order of the last frames matters: EXIT is sent only after {@code start()} returned, so no OUTPUT can
     * follow it. A cancellation still ends with EXIT - the process was stopped, which is an outcome - while a
     * real engine failure travels as DOCKER_FAILED. A send path that already failed owns no further frames.
     */
    private void runExec(DockerExecOpen open, ActiveExec exec) {
        if (closing || exec.ended) {
            activeExec.compareAndSet(exec, null);
            return;
        }
        DockerDaemon.ExecSession session = null;
        Thread pump = null;
        try {
            session = docker.exec(
                    open.containerId(),
                    open.user(),
                    open.command(),
                    output -> emitExec(open.requestId(), exec, output),
                    exec::reportExit,
                    exec.cancelled::get);
            exec.session = session;
            if (closing || exec.ended || exec.cancelled.get()) {
                // A cancel that arrived between the open call and this assignment could not reach the
                // session - there was no session to cancel - so the flag it set is the only record. Start
                // the session anyway and the process runs on nobody can stop.
                stopExec(exec);
                return;
            }
            pump = Thread.ofVirtual()
                    .name("docker-exec-stdin-" + open.requestId(), 0)
                    .start(() -> pumpStdin(exec));
            exec.stdinPump = pump;
            session.start();
            if (exec.stdinFailure != null) {
                sendFailure(open.requestId(), exec, exec.stdinFailure);
            } else {
                sendExit(open.requestId(), exec);
            }
        } catch (RuntimeException e) {
            if (exec.ended || closing || exec.sendFailed) {
                return;
            }
            if (exec.stdinFailure != null) {
                sendFailure(open.requestId(), exec, exec.stdinFailure);
            } else if (exec.cancelled.get()) {
                // A daemon that reports the closed attach as an error is describing the stop we asked for.
                sendExit(open.requestId(), exec);
            } else {
                sendFailure(open.requestId(), exec, e);
            }
        } finally {
            exec.ended = true;
            if (pump != null) {
                pump.interrupt();
            }
            activeExec.compareAndSet(exec, null);
            if (session != null) {
                try {
                    session.close();
                } catch (RuntimeException e) {
                    LOG.log(
                            System.Logger.Level.DEBUG,
                            () -> "could not release exec " + open.requestId() + ": "
                                    + e.getClass().getSimpleName());
                }
            }
        }
    }

    /**
     * Writes queued stdin commands on one thread, preserving the order the control plane sent them. A write can
     * block for as long as the process refuses to read; parking here keeps that cost off both the socket and
     * the engine callback threads.
     */
    private void pumpStdin(ActiveExec exec) {
        DockerDaemon.ExecSession session = exec.session;
        if (session == null) {
            return;
        }
        try {
            while (true) {
                StdinCommand command = exec.stdin.take();
                if (command.text() != null) {
                    exec.stdinBytes.addAndGet(-command.text().length());
                }
                if (exec.ended || exec.cancelled.get()) {
                    return;
                }
                if (command.endOfInput()) {
                    session.closeInput();
                    return;
                }
                session.input(command.text());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            if (exec.ended || exec.cancelled.get()) {
                return;
            }
            // The process stopped accepting input while the session was live. Remember the cause so the run
            // sends one failure frame instead of an EXIT that would claim a clean process end.
            exec.stdinFailure = e;
            try {
                session.cancel();
            } catch (RuntimeException cancelFailure) {
                LOG.log(
                        System.Logger.Level.DEBUG,
                        () -> "could not cancel exec " + exec.requestId + " after a stdin failure: "
                                + cancelFailure.getClass().getSimpleName());
            }
        }
    }

    /**
     * Splits one engine frame at the protocol's output ceiling, never between the halves of a surrogate pair.
     * The engine emits bytes and does not know the session's frame budget; the worker is where that budget is.
     */
    private void emitExec(String requestId, ActiveExec exec, DockerDaemon.ExecOutput output) {
        String text = output.text();
        int start = 0;
        while (start < text.length()) {
            if (closing || exec.ended || exec.cancelled.get() || exec.sendFailed) {
                return;
            }
            int end = Math.min(start + DockerExecOutput.MAX_TEXT_CHARS, text.length());
            if (end < text.length() && Character.isLowSurrogate(text.charAt(end))) {
                end--;
            }
            String part = text.substring(start, end);
            start = end;
            if (part.isEmpty()) {
                continue;
            }
            try {
                sender.send(MsgType.DOCKER_EXEC_OUTPUT, new DockerExecOutput(requestId, output.stream(), part));
            } catch (RuntimeException e) {
                // The session's send path is gone. Stopping the engine stream is the only useful answer; there
                // is no channel left for a failure frame either.
                exec.sendFailed = true;
                throw e;
            }
        }
    }

    /** Sends the one frame that ends a session normally, unless the session or the send path is already gone. */
    private void sendExit(String requestId, ActiveExec exec) {
        if (closing || exec.ended || exec.sendFailed) {
            return;
        }
        Integer code = exec.exitCode.get();
        try {
            sender.send(
                    MsgType.DOCKER_EXEC_EXIT,
                    new DockerExecExit(requestId, code == null ? DockerExecExit.UNKNOWN_EXIT_CODE : code));
        } catch (RuntimeException e) {
            exec.sendFailed = true;
            LOG.log(System.Logger.Level.DEBUG, () -> "could not send the exit of exec " + requestId);
        }
    }

    private void sendFailure(String requestId, ActiveExec exec, RuntimeException failure) {
        if (closing || exec.ended || exec.sendFailed) {
            return;
        }
        try {
            sender.send(MsgType.DOCKER_FAILED, dockerFailure(requestId, failure));
        } catch (RuntimeException e) {
            exec.sendFailed = true;
            LOG.log(System.Logger.Level.DEBUG, () -> "could not send the failure of exec " + requestId);
        }
    }

    /**
     * Stops one session from any thread. Both switches are set before the engine is touched: a cancel that
     * arrived while the session was still being opened must be visible to the task that is about to start it.
     */
    private void stopExec(ActiveExec exec) {
        exec.cancelled.set(true);
        DockerDaemon.ExecSession session = exec.session;
        if (session != null) {
            try {
                session.cancel();
            } catch (RuntimeException e) {
                LOG.log(
                        System.Logger.Level.DEBUG,
                        () -> "could not cancel exec " + exec.requestId + ": "
                                + e.getClass().getSimpleName());
            }
        }
        Thread pump = exec.stdinPump;
        if (pump != null) {
            pump.interrupt();
        }
    }

    /**
     * One live exec: the cancel flag the engine polls, the ordered stdin queue, the code the exit consumer
     * reported, and the session's end state. Separate from {@link ActiveLog} because the two caps are separate.
     */
    private static final class ActiveExec {

        private static final int STDIN_MAX_ITEMS = 256;

        /** One mebibyte queued but not yet written; the count alone cannot bound a paste-sized write. */
        private static final long STDIN_MAX_BYTES = 1024L * 1024L;

        private final String requestId;
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private final BlockingQueue<StdinCommand> stdin = new LinkedBlockingQueue<>(STDIN_MAX_ITEMS);
        private final AtomicLong stdinBytes = new AtomicLong();
        private final AtomicReference<Integer> exitCode = new AtomicReference<>();
        private volatile DockerDaemon.ExecSession session;
        private volatile Thread stdinPump;
        private volatile boolean stdinClosed;
        private volatile boolean ended;
        private volatile boolean sendFailed;
        private volatile RuntimeException stdinFailure;

        /**
         * Queues one write under both bounds, returning false when either is crossed. The bytes are
         * accounted when the pump takes the write, so the budget tracks what is genuinely still queued.
         */
        private boolean offerStdin(StdinCommand command) {
            long bytes = command.text() == null ? 0 : command.text().length();
            if (stdinBytes.get() + bytes > STDIN_MAX_BYTES) {
                return false;
            }
            if (!stdin.offer(command)) {
                return false;
            }
            stdinBytes.addAndGet(bytes);
            return true;
        }

        ActiveExec(String requestId) {
            this.requestId = requestId;
        }

        void reportExit(int code) {
            exitCode.compareAndSet(null, code);
        }
    }

    /** One stdin action, queued in the order the control plane sent it; end-of-input is its own element. */
    private record StdinCommand(String text, boolean endOfInput) {

        static StdinCommand input(String text) {
            return new StdinCommand(text, false);
        }

        static StdinCommand end() {
            return new StdinCommand(null, true);
        }
    }

    private void reject(String requestId, String reason) {
        commands.submit(() -> {
            if (closing) {
                return;
            }
            sender.send(MsgType.DOCKER_FAILED, new DockerFailure(requestId, reason));
        });
    }

    /** One live stream: the cancel flag the engine polls, the chunk counter and whether sending already failed. */
    private static final class ActiveLog {

        private final String requestId;
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private final AtomicLong sequence = new AtomicLong();
        private volatile boolean sendFailed;

        /** The session that opened this stream ended; there is nobody left to answer, so no close frame. */
        private volatile boolean ended;

        ActiveLog(String requestId) {
            this.requestId = requestId;
        }
    }

    private void remove(DockerImageRemoveRequest request) {
        if (docker == null) {
            sender.send(MsgType.DOCKER_FAILED, new DockerFailure(request.requestId(), NO_ENGINE));
            return;
        }
        try {
            docker.removeImage(request.image(), request.force());
            sender.send(
                    MsgType.DOCKER_IMAGE_REMOVE_RESULT,
                    new DockerImageRemoveResult(request.requestId(), request.image()));
        } catch (RuntimeException e) {
            sender.send(MsgType.DOCKER_FAILED, dockerFailure(request.requestId(), e));
        }
    }

    /**
     * Turns one engine failure into the small vocabulary the control plane stores in {@code reason=}. The previous
     * sentence was the same for a bad credential, a missing image and a dead socket, so an operator could not tell
     * which next step to take. The cause chain is walked because the daemon wraps everything in its own exception
     * to keep one answer for "no engine"; the class it wrapped is the fact worth keeping.
     */
    private static DockerFailure dockerFailure(String requestId, RuntimeException failure) {
        String reason = "ENGINE_UNAVAILABLE";
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof StdinBudgetExhaustedException) {
                reason = "STDIN_BUDGET";
                break;
            }
            if (cause instanceof UnauthorizedException) {
                reason = "UNAUTHORIZED";
                break;
            }
            if (cause instanceof NotFoundException) {
                reason = "NOT_FOUND";
                break;
            }
            if (cause instanceof ConflictException) {
                reason = "CONFLICT";
                break;
            }
            if (cause instanceof BadRequestException) {
                reason = "REJECTED";
                break;
            }
        }
        if ("ENGINE_UNAVAILABLE".equals(reason) && failure.getMessage() != null) {
            String message = failure.getMessage().toLowerCase(Locale.ROOT);
            if (message.contains("manifest unknown")) {
                reason = "MANIFEST_UNKNOWN";
            } else if (message.contains("no such")) {
                reason = "NOT_FOUND";
            }
        }
        // The class name only: a docker-java message can carry the engine's own text, and the host it names may be
        // DOCKER_HOST with credentials in the user-info part.
        LOG.log(
                System.Logger.Level.WARNING,
                "docker request " + requestId + " failed: " + failure.getClass().getSimpleName() + " (" + reason + ")");
        return new DockerFailure(requestId, reason);
    }

    /** The one sentence an agent without a probed engine answers: a capability it never advertised. */
    private static final String NO_ENGINE = "this agent serves no docker engine";

    /**
     * The reason a second log stream or a second exec open gets while one is running. It is capacity, not an
     * engine failure: the caller's next step is to close the stream it already has, which is why it is its own
     * code and not ENGINE_UNAVAILABLE.
     */
    private static final String BUSY = "BUSY";
}
