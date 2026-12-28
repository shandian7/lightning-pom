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

import com.lightningpom.core.port.DockerSwarmDaemon;
import com.lightningpom.core.port.DockerSwarmException;
import com.lightningpom.protocol.DockerFailure;
import com.lightningpom.protocol.DockerLogCancel;
import com.lightningpom.protocol.DockerLogClose;
import com.lightningpom.protocol.DockerLogCloseReason;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.SwarmFailureReason;
import com.lightningpom.protocol.SwarmListRequest;
import com.lightningpom.protocol.SwarmLogOpen;
import com.lightningpom.protocol.SwarmNodesResult;
import com.lightningpom.protocol.SwarmServiceActionRequest;
import com.lightningpom.protocol.SwarmServiceActionResult;
import com.lightningpom.protocol.SwarmServiceUpsertRequest;
import com.lightningpom.protocol.SwarmServiceUpsertResult;
import com.lightningpom.protocol.SwarmServicesResult;
import com.lightningpom.protocol.SwarmTasksResult;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The agent half of the Swarm frames: answers every request off the socket thread, on the same virtual-thread
 * executor the commands use.
 *
 * <p>The executor is what keeps a slow engine socket from holding the session's reader: heartbeats and every
 * other frame would queue behind it, and a session that misses its heartbeat is a session the control plane
 * tears down - taking the machine's transfers and commands with it.
 *
 * <p>An engine failure is the failure frame Docker already has, not an ERROR frame: the control plane refuses
 * ERROR on the agent endpoint, and a machine that is not a Swarm manager is an answer rather than a protocol
 * violation. The reason is one of two codes, because the operator's next step differs: {@code
 * SWARM_UNAVAILABLE} says this machine cannot answer - it is not a manager, it has not joined a swarm, or its
 * engine is not there - and {@code SWARM_REJECTED} says the engine refused the question.
 */
final class AgentSwarmWorker {

    private static final System.Logger LOG = System.getLogger(AgentSwarmWorker.class.getName());

    private final DockerSwarmDaemon swarm;
    private final ExecutorService commands;
    private final AgentFrameSender sender;

    /** One log stream at a time, the same capacity rule the container log path applies to one machine. */
    private final AtomicReference<ActiveLog> activeLog = new AtomicReference<>();

    private volatile boolean closing;

    AgentSwarmWorker(DockerSwarmDaemon swarm, ExecutorService commands, AgentFrameSender sender) {
        this.swarm = swarm;
        this.commands = commands;
        this.sender = sender;
    }

    /** Answers one Swarm listing, including the answer that there is nothing to ask. */
    void list(SwarmListRequest request) {
        commands.execute(() -> answerList(request));
    }

    private void answerList(SwarmListRequest request) {
        if (swarm == null) {
            sender.send(
                    MsgType.DOCKER_FAILED,
                    new DockerFailure(request.requestId(), SwarmFailureReason.SWARM_UNAVAILABLE.name()));
            return;
        }
        try {
            switch (request.resource()) {
                case NODES -> {
                    var capped = AgentFrameCap.capped(swarm.swarmNodes());
                    sender.send(
                            MsgType.SWARM_NODES_RESULT,
                            new SwarmNodesResult(request.requestId(), capped.items(), capped.truncated()));
                }
                case SERVICES -> {
                    var capped = AgentFrameCap.capped(swarm.swarmServices());
                    sender.send(
                            MsgType.SWARM_SERVICES_RESULT,
                            new SwarmServicesResult(request.requestId(), capped.items(), capped.truncated()));
                }
                case TASKS -> {
                    var capped = AgentFrameCap.capped(swarm.swarmTasks());
                    sender.send(
                            MsgType.SWARM_TASKS_RESULT,
                            new SwarmTasksResult(request.requestId(), capped.items(), capped.truncated()));
                }
            }
        } catch (DockerSwarmException e) {
            sender.send(MsgType.DOCKER_FAILED, new DockerFailure(request.requestId(), reasonOf(e)));
        } catch (RuntimeException _) {
            // Anything the daemon did not classify is still one fact to the caller: this machine cannot answer.
            sender.send(
                    MsgType.DOCKER_FAILED,
                    new DockerFailure(request.requestId(), SwarmFailureReason.SWARM_UNAVAILABLE.name()));
        }
    }

    /** Changes one service off the socket thread, then answers acceptance - never the resulting state. */
    void change(SwarmServiceActionRequest request) {
        commands.execute(() -> answerChange(request));
    }

    private void answerChange(SwarmServiceActionRequest request) {
        if (swarm == null) {
            sender.send(
                    MsgType.DOCKER_FAILED,
                    new DockerFailure(request.requestId(), SwarmFailureReason.SWARM_UNAVAILABLE.name()));
            return;
        }
        try {
            if (request.action().isCluster()) {
                swarm.changeCluster(request.action(), request.cluster());
                sender.send(
                        MsgType.SWARM_SERVICE_ACTION_RESULT,
                        new SwarmServiceActionResult(request.requestId(), request.action(), null, nodeTarget(request)));
            } else {
                swarm.changeService(
                        request.action(),
                        request.serviceId(),
                        request.confirmName(),
                        request.image(),
                        request.version() == null ? -1 : request.version());
                sender.send(
                        MsgType.SWARM_SERVICE_ACTION_RESULT,
                        new SwarmServiceActionResult(request.requestId(), request.action(), request.serviceId()));
            }
        } catch (DockerSwarmException e) {
            sender.send(MsgType.DOCKER_FAILED, new DockerFailure(request.requestId(), reasonOf(e)));
        } catch (RuntimeException _) {
            sender.send(
                    MsgType.DOCKER_FAILED,
                    new DockerFailure(request.requestId(), SwarmFailureReason.SWARM_UNAVAILABLE.name()));
        }
    }

    /** Creates or rewrites one whole service off the socket thread. */
    void upsert(SwarmServiceUpsertRequest request) {
        commands.execute(() -> answerUpsert(request));
    }

    private void answerUpsert(SwarmServiceUpsertRequest request) {
        if (swarm == null) {
            sender.send(
                    MsgType.DOCKER_FAILED,
                    new DockerFailure(request.requestId(), SwarmFailureReason.SWARM_UNAVAILABLE.name()));
            return;
        }
        try {
            String id = swarm.upsertService(
                    request.spec(), request.serviceId(), request.version() == null ? 0 : request.version());
            sender.send(
                    MsgType.SWARM_SERVICE_UPSERT_RESULT,
                    new SwarmServiceUpsertResult(request.requestId(), id, request.isCreate()));
        } catch (DockerSwarmException e) {
            sender.send(MsgType.DOCKER_FAILED, new DockerFailure(request.requestId(), reasonOf(e)));
        } catch (RuntimeException _) {
            sender.send(
                    MsgType.DOCKER_FAILED,
                    new DockerFailure(request.requestId(), SwarmFailureReason.SWARM_UNAVAILABLE.name()));
        }
    }

    /** Opens one service's or task's log stream; a second open while one runs is answered BUSY, not queued. */
    void openLog(SwarmLogOpen open) {
        if (closing) {
            return;
        }
        if (swarm == null) {
            failure(open.requestId(), SwarmFailureReason.SWARM_UNAVAILABLE.name());
            return;
        }
        ActiveLog stream = new ActiveLog(open.requestId());
        if (!activeLog.compareAndSet(null, stream)) {
            failure(open.requestId(), "BUSY");
            return;
        }
        if (closing) {
            activeLog.compareAndSet(stream, null);
            stream.cancelled.set(true);
            return;
        }
        commands.execute(() -> streamLogs(open, stream));
    }

    /** A cancel names a stream; stopping one that already ended is not an error. */
    void cancelLog(DockerLogCancel cancel) {
        ActiveLog stream = activeLog.get();
        if (stream != null && stream.requestId.equals(cancel.requestId())) {
            stream.cancelled.set(true);
        }
    }

    /** Ends the stream an ended session owned, without sending anything on the dead socket. */
    void sessionEnded() {
        ActiveLog stream = activeLog.getAndSet(null);
        if (stream != null) {
            stream.ended = true;
            stream.cancelled.set(true);
        }
    }

    void close() {
        closing = true;
        sessionEnded();
    }

    private void streamLogs(SwarmLogOpen open, ActiveLog stream) {
        if (closing || stream.ended) {
            activeLog.compareAndSet(stream, null);
            return;
        }
        try {
            swarm.logs(
                    open.target(),
                    open.targetId(),
                    open.tail(),
                    open.follow(),
                    chunk -> emit(open.requestId(), stream, chunk.text()),
                    stream.cancelled::get);
            endLog(open.requestId(), stream, stream.cancelled.get());
        } catch (DockerSwarmException e) {
            if (stream.cancelled.get() || closing) {
                endLog(open.requestId(), stream, true);
            } else if (!stream.sendFailed && !stream.ended) {
                failure(open.requestId(), reasonOf(e));
            }
        } catch (RuntimeException _) {
            if (stream.cancelled.get() || closing) {
                endLog(open.requestId(), stream, true);
            } else if (!stream.sendFailed && !stream.ended) {
                failure(open.requestId(), SwarmFailureReason.SWARM_UNAVAILABLE.name());
            }
        } finally {
            activeLog.compareAndSet(stream, null);
        }
    }

    private void emit(String requestId, ActiveLog stream, String text) {
        LogChunkSplitter.emit(
                sender,
                MsgType.SWARM_LOG_CHUNK,
                requestId,
                stream.sequence,
                text,
                () -> closing || stream.ended || stream.cancelled.get(),
                () -> stream.sendFailed = true);
    }

    private void endLog(String requestId, ActiveLog stream, boolean cancelled) {
        if (closing || stream.sendFailed || stream.ended) {
            return;
        }
        try {
            sender.send(
                    MsgType.SWARM_LOG_CLOSE,
                    new DockerLogClose(
                            requestId, cancelled ? DockerLogCloseReason.CANCELLED : DockerLogCloseReason.COMPLETED));
        } catch (RuntimeException _) {
            LOG.log(System.Logger.Level.DEBUG, () -> "could not send the close of swarm log " + requestId);
        }
    }

    private void failure(String requestId, String reason) {
        sender.send(MsgType.DOCKER_FAILED, new DockerFailure(requestId, reason));
    }

    private static final class ActiveLog {

        private final String requestId;
        private final AtomicLong sequence = new AtomicLong();
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private volatile boolean ended;
        private volatile boolean sendFailed;

        ActiveLog(String requestId) {
            this.requestId = requestId;
        }
    }

    /** The node a node action names; the swarm-level actions name none. */
    private static String nodeTarget(SwarmServiceActionRequest request) {
        return switch (request.action()) {
            case REMOVE_NODE, UPDATE_NODE -> request.cluster().nodeId();
            default -> null;
        };
    }

    /** The daemon's reason in the vocabulary the control plane reads. */
    private static String reasonOf(DockerSwarmException failure) {
        return switch (failure.reason()) {
            case UNAVAILABLE -> SwarmFailureReason.SWARM_UNAVAILABLE.name();
            case REJECTED -> SwarmFailureReason.SWARM_REJECTED.name();
        };
    }
}
