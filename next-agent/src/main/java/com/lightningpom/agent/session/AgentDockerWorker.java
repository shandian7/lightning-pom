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

import com.lightningpom.core.port.DockerDaemon;
import com.lightningpom.protocol.DockerActionRequest;
import com.lightningpom.protocol.DockerExecCancel;
import com.lightningpom.protocol.DockerExecClose;
import com.lightningpom.protocol.DockerExecInput;
import com.lightningpom.protocol.DockerExecOpen;
import com.lightningpom.protocol.DockerFailure;
import com.lightningpom.protocol.DockerImageRemoveRequest;
import com.lightningpom.protocol.DockerListRequest;
import com.lightningpom.protocol.DockerLogCancel;
import com.lightningpom.protocol.DockerLogOpen;
import com.lightningpom.protocol.DockerPullCancel;
import com.lightningpom.protocol.DockerPullRequest;
import com.lightningpom.protocol.MsgType;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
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
    private final DockerRequestAnswers requests;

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
    private final AtomicReference<ActiveLogState> activeLog = new AtomicReference<>();

    /**
     * The one interactive exec this agent may run. It is a second slot, not a share of the log slot: a log
     * drawer and an exec terminal are independent conversations, and the log cap exists for the send channel,
     * which both already serialize on. Like the log slot, the registration happens before the long task is
     * submitted, so two OPENs cannot both pass the check.
     */
    private final AtomicReference<ActiveExecState> activeExec = new AtomicReference<>();

    /** Set before the command executor is stopped; no frame may be sent after the session is over. */
    private volatile boolean closing;

    AgentDockerWorker(DockerDaemon docker, ExecutorService commands, AgentFrameSender sender) {
        this.docker = docker;
        this.commands = commands;
        this.sender = sender;
        this.requests = new DockerRequestAnswers(docker, sender, pullCancels);
    }

    /** Answers one Docker listing, including the answer that there is nothing to ask. */
    void list(DockerListRequest request) {
        commands.execute(() -> requests.list(request));
    }

    void action(DockerActionRequest request) {
        commands.execute(() -> requests.action(request));
    }

    void pull(DockerPullRequest request) {
        commands.execute(() -> requests.pull(request));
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
        commands.execute(() -> requests.remove(request));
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
            reject(open.requestId(), DockerRequestAnswers.NO_ENGINE);
            return;
        }
        ActiveLogState stream = new ActiveLogState(open.requestId());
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
        commands.execute(() -> AgentDockerLogStream.streamLogs(
                docker, sender, () -> closing, open, stream, () -> activeLog.compareAndSet(stream, null)));
    }

    /** A cancel names a stream; stopping one that already ended is not an error. */
    void cancelLog(DockerLogCancel cancel) {
        ActiveLogState stream = activeLog.get();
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
            reject(open.requestId(), DockerRequestAnswers.NO_ENGINE);
            return;
        }
        ActiveExecState exec = new ActiveExecState(open.requestId());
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
        commands.execute(() -> runExec(open, exec));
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
        ActiveExecState exec = activeExec.get();
        if (exec == null || !exec.requestId.equals(input.requestId()) || exec.stdinClosed) {
            return;
        }
        ActiveExecState.StdinCommand command = ActiveExecState.StdinCommand.input(input.text());
        if (!exec.offerStdin(command)) {
            exec.stdinFailure = new StdinBudgetExhaustedException();
            DockerExecFrames.stopExec(exec);
        }
    }

    /** Ends stdin, in queue order after any input already typed; the process itself keeps running. */
    void closeExec(DockerExecClose close) {
        ActiveExecState exec = activeExec.get();
        if (exec == null || !exec.requestId.equals(close.requestId())) {
            return;
        }
        exec.stdinClosed = true;
        if (!exec.stdin.offer(ActiveExecState.StdinCommand.end())) {
            // offerStdin reserves one slot for this marker; a refusal means the queue invariant broke, and
            // failing the session is better than leaving stdin open on a full queue.
            exec.stdinFailure = new StdinBudgetExhaustedException();
            DockerExecFrames.stopExec(exec);
        }
    }

    /** Stops one session; cancelling one that already ended is not an error. */
    void cancelExec(DockerExecCancel cancel) {
        ActiveExecState exec = activeExec.get();
        if (exec != null && exec.requestId.equals(cancel.requestId())) {
            DockerExecFrames.stopExec(exec);
        }
    }

    /**
     * Ends the exec an ended session owned, without ending this dispatcher. No EXIT frame is sent: the socket
     * that opened the request is gone, and the replacement session never heard of the request id.
     */
    void sessionEnded() {
        ActiveLogState stream = activeLog.getAndSet(null);
        if (stream != null) {
            stream.ended = true;
            stream.cancelled.set(true);
        }
        ActiveExecState exec = activeExec.getAndSet(null);
        if (exec != null) {
            // No exit frame: the socket this request belonged to is gone, and the replacement session never
            // heard of the request id.
            exec.ended = true;
            DockerExecFrames.stopExec(exec);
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

    private void reject(String requestId, String reason) {
        commands.execute(() -> {
            if (closing) {
                return;
            }
            sender.send(MsgType.DOCKER_FAILED, new DockerFailure(requestId, reason));
        });
    }

    /**
     * Runs one exec to its end off the socket thread. The engine call blocks for as long as the process runs;
     * a virtual thread per task means a terminal waiting for input does not delay a heartbeat.
     *
     * <p>Order of the last frames matters: EXIT is sent only after {@code start()} returned, so no OUTPUT can
     * follow it. A cancellation still ends with EXIT - the process was stopped, which is an outcome - while a
     * real engine failure travels as DOCKER_FAILED. A send path that already failed owns no further frames.
     */
    private void runExec(DockerExecOpen open, ActiveExecState exec) {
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
                    output -> DockerExecFrames.emitExec(sender, () -> closing, open.requestId(), exec, output),
                    exec::reportExit,
                    exec.cancelled::get);
            exec.session = session;
            if (closing || exec.ended || exec.cancelled.get()) {
                // A cancel that arrived between the open call and this assignment could not reach the
                // session - there was no session to cancel - so the flag it set is the only record. Start
                // the session anyway and the process runs on nobody can stop.
                DockerExecFrames.stopExec(exec);
                return;
            }
            pump = startStdinPump(open, exec);
            session.start();
            sendTerminalFrame(open.requestId(), exec, null);
        } catch (RuntimeException e) {
            if (exec.ended || closing || exec.sendFailed) {
                return;
            }
            sendTerminalFrame(open.requestId(), exec, e);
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

    private Thread startStdinPump(DockerExecOpen open, ActiveExecState exec) {
        Thread pump = Thread.ofVirtual()
                .name("docker-exec-stdin-" + open.requestId(), 0)
                .start(() -> DockerExecFrames.pumpStdin(exec));
        exec.stdinPump = pump;
        return pump;
    }

    /**
     * Sends the frame that ends an exec: a stdin failure owns the body, a cancellation still reports the exit it
     * asked for, and any other runtime failure travels as the engine's own refusal.
     */
    private void sendTerminalFrame(String requestId, ActiveExecState exec, RuntimeException failure) {
        if (exec.stdinFailure != null) {
            DockerExecFrames.sendFailure(sender, () -> closing, requestId, exec, exec.stdinFailure);
        } else if (failure == null || exec.cancelled.get()) {
            DockerExecFrames.sendExit(sender, () -> closing, requestId, exec);
        } else {
            DockerExecFrames.sendFailure(sender, () -> closing, requestId, exec, failure);
        }
    }

    /**
     * The reason a second log stream or a second exec open gets while one is running. It is capacity, not an
     * engine failure: the caller's next step is to close the stream it already has, which is why it is its own
     * code and not ENGINE_UNAVAILABLE.
     */
    private static final String BUSY = "BUSY";
}
