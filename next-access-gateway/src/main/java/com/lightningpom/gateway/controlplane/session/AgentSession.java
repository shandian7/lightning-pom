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
package com.lightningpom.gateway.controlplane.session;

import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.build.BuildListener;
import com.lightningpom.core.build.BuildRun;
import com.lightningpom.core.port.AgentSessionRegistry.Route;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.CommandRefusedException;
import com.lightningpom.core.port.CommandResultLostException;
import com.lightningpom.core.port.DockerExecListener;
import com.lightningpom.core.port.DockerLogListener;
import com.lightningpom.core.port.DockerRejectedException;
import com.lightningpom.protocol.AgentUpgradeApplyAck;
import com.lightningpom.protocol.AgentUpgradeOfferAck;
import com.lightningpom.protocol.AgentUpgradeReport;
import com.lightningpom.protocol.BuildEnd;
import com.lightningpom.protocol.BuildLogChunk;
import com.lightningpom.protocol.CommandAbort;
import com.lightningpom.protocol.CommandOutput;
import com.lightningpom.protocol.CommandRefused;
import com.lightningpom.protocol.CommandResult;
import com.lightningpom.protocol.DockerActionResult;
import com.lightningpom.protocol.DockerExecExit;
import com.lightningpom.protocol.DockerExecOutput;
import com.lightningpom.protocol.DockerImageRemoveResult;
import com.lightningpom.protocol.DockerLogChunk;
import com.lightningpom.protocol.DockerLogClose;
import com.lightningpom.protocol.DockerPullProgress;
import com.lightningpom.protocol.DockerPullResult;
import com.lightningpom.protocol.DockerResource;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.ErrorFrame;
import com.lightningpom.protocol.FileCancel;
import com.lightningpom.protocol.FileManageResult;
import com.lightningpom.protocol.FileWriteResult;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.NodeMetrics;
import com.lightningpom.protocol.OpaqueBytes;
import com.lightningpom.protocol.ProtocolVersion;
import com.lightningpom.protocol.ServiceActionResult;
import com.lightningpom.protocol.ServiceDefinitionAck;
import com.lightningpom.protocol.ServiceLogResult;
import com.lightningpom.protocol.SvnInfoResult;
import com.lightningpom.protocol.SwarmResource;
import com.lightningpom.protocol.SwarmServiceActionResult;
import com.lightningpom.protocol.SwarmServiceUpsertResult;
import com.lightningpom.protocol.TransferFrame;
import com.lightningpom.session.FrameCodec;
import com.lightningpom.session.InvalidFrameException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;

/**
 * One authenticated-or-pending agent connection.
 *
 * <p>Sends go through a decorating session: {@code WebSocketSession} is not safe for concurrent use,
 * and a heartbeat racing a command dispatch would otherwise corrupt the stream.
 */
public final class AgentSession {

    /**
     * How long one frame may sit in the delegate's send queue before the decorator gives up on the
     * session. Kept separate from the buffer budget because they answer different questions: this one is
     * about a stalled peer, that one about how much we are willing to hold for it.
     */
    private static final int SEND_TIME_LIMIT_MILLIS = 5_000;

    /**
     * Bytes the decorator may hold while a send is already in progress.
     *
     * <p>Deliberately not {@link FrameCodec#MAX_FRAME_CHARS}, which caps one inbound frame: sharing it
     * made the budget exactly one maximal frame, so the second queued frame pushed the buffer over the
     * limit and the decorator terminated the session as unreliable — a dropped connection in the field,
     * not a queue that was too tight. Sized for the transfer window: four unacknowledged chunks plus one.
     */
    private static final int SEND_BUFFER_BYTES = 5 * FrameCodec.MAX_FRAME_CHARS;

    /**
     * How many consecutive heartbeats must omit a command before its result is called lost. Two, because one
     * absence is produced by two ordinary races: a dispatch still on the wire when the agent took its
     * snapshot, and a result handed to the transport but not yet decoded here. A whole heartbeat interval
     * later neither is still in flight.
     */
    private static final int IDLE_REPORTS_BEFORE_LOST = 2;

    private final FrameCodec codec;
    private final String sessionId;
    private final AgentRecord agent;
    private final WebSocketSession transport;
    /** The last host sample this session sent; null until the agent's first NODE_METRICS frame. */
    private volatile NodeMetrics latestMetrics;

    private final AtomicLong seq = new AtomicLong();
    private final Map<String, PendingCommand> awaiting = new ConcurrentHashMap<>();

    /**
     * The Docker and Swarm frame families: every listing, action, pull, removal, log and exec conversation
     * this session carries, with the close that ends them all. Extracted from sibling fields here so
     * each family's maps and their reasons live together; the per-family methods below stay put and delegate.
     */
    private final DockerFamilyState dockerFamily = new DockerFamilyState();

    /**
     * The service, file and upgrade families: the single-ack conversations. Same shape and same reason as
     * {@link #dockerFamily}.
     */
    private final ServiceFamilyState serviceFamily = new ServiceFamilyState();

    /**
     * Build sessions this runner is carrying, one per run. A separate map because the terminal is different:
     * a build ends with the command's exit code or a platform reason, and the gateway keeps the transcript
     * itself - this map only routes frames to the right listener. One terminal may reach a listener.
     */
    private final Map<String, BuildWaiter> builds = new ConcurrentHashMap<>();

    /**
     * SVN revision polls this runner is carrying. One future per request: the caller blocks on it for
     * a read that has no transcript and no run row, so an answer that never comes must end as an exception the
     * scheduler can log rather than a scan that waits forever.
     */
    private final PendingAnswers<SvnInfoResult> svnInfos = new PendingAnswers<>();

    /**
     * Replies for transfers in flight, one bounded queue each.
     *
     * <p>Acks are demanded by number rather than remembered as a future because they arrive faster than any
     * caller can await them; the queue is bounded, so a stuck sender is the one that blocks, not the heap.
     */
    private final Map<String, BlockingQueue<TransferFrame>> transfers = new ConcurrentHashMap<>();

    private volatile OpaqueBytes outstandingNonce;
    private final AtomicReference<State> state = new AtomicReference<>(State.PENDING);
    private final Object commandLock = new Object();
    private volatile List<String> capabilities = List.of();
    private volatile String helloVersion;
    private volatile Route route;

    /**
     * When this side of the handshake began. A session that never answers its challenge must not be able to
     * squat a connection slot forever, and this is the only clock the sweep has: the agent is trusted with
     * the signature, not with remembering to close.
     */
    private final Instant createdAt = Instant.now();
    /**
     * The last running-command list this machine reported, or null when it has never beaten: the only answer
     * this instance can give about a command it is not awaiting, and an instruction for something the machine
     * says it is not running would be filed forever rather than ignored.
     */
    private volatile List<String> lastReportedRunning;

    /**
     * Commands this session has already been told to stop, kept until the machine stops reporting them.
     *
     * <p>Not paranoia about double work: an agent answers an abort for something it is not running with an
     * {@code ERROR} frame, and that frame is a non-fatal refusal. Filing is possible on any instance, so
     * without this set two beats could deliver the same instruction and the agent would log the refusal twice.
     */
    private final Set<String> abortsSent = ConcurrentHashMap.newKeySet();

    public AgentSession(FrameCodec codec, String sessionId, AgentRecord agent, WebSocketSession transport) {
        this.codec = codec;
        this.sessionId = sessionId;
        this.agent = agent;
        this.transport = new ConcurrentWebSocketSessionDecorator(transport, SEND_TIME_LIMIT_MILLIS, SEND_BUFFER_BYTES);
    }

    public String sessionId() {
        return sessionId;
    }

    /** One sample, replacing the previous one; a sample is a fact about now, not history. */
    public void recordMetrics(NodeMetrics metrics) {
        this.latestMetrics = Objects.requireNonNull(metrics, "metrics");
    }

    public NodeMetrics latestMetrics() {
        return latestMetrics;
    }

    public AgentRecord agent() {
        return agent;
    }

    public boolean isAuthenticated() {
        return state.get() == State.ACTIVE;
    }

    /** When the handshake started, for the sweep that retires sessions which never answer. */
    Instant createdAt() {
        return createdAt;
    }

    public void markAuthenticated() {
        if (!tryActivate()) {
            throw new IllegalStateException("agent session is already closed");
        }
    }

    boolean tryActivate() {
        return state.compareAndSet(State.PENDING, State.ACTIVE);
    }

    void route(Route route) {
        this.route = route;
    }

    Route route() {
        return route;
    }

    void declareVersion(String version) {
        this.helloVersion = version;
    }

    String helloVersion() {
        return helloVersion;
    }

    enum State {
        PENDING,
        ACTIVE,
        CLOSING,
        CLOSED
    }

    /**
     * Records what the agent said it can do, at HELLO time.
     *
     * <p>An agent that does not know a message type ignores the frame rather than reporting it, so a request
     * for something it never advertised would hang until the transfer expires. Asking first turns that into
     * an answer the operator can read.
     */
    public void advertise(List<String> advertised) {
        capabilities = advertised == null ? List.of() : List.copyOf(advertised);
    }

    List<String> capabilities() {
        return capabilities;
    }

    boolean supportsFiles() {
        return capabilities.contains("files");
    }

    boolean supportsUpgrade() {
        return capabilities.contains("agent.upgrade");
    }

    boolean supportsCommandAbort() {
        return capabilities.contains("command-abort");
    }

    /**
     * Whether this machine declared local execution roots and an enforcing policy, which is the only condition
     * under which a root-scoped V2 dispatch may be sent. An older agent never names the capability; reading
     * absence as "send the old frame" is a decision the caller makes explicitly, not a silent fallback here.
     */
    boolean supportsExecPolicy() {
        return capabilities.contains("exec.policy");
    }

    /**
     * Whether this agent's heartbeat really carries the commands it is running. An agent that predates the
     * field reports an empty list every time, so reconciling against it would call every command lost.
     */
    boolean reportsRunningCommands() {
        return capabilities.contains("running-commands");
    }

    /**
     * Whether this agent's heartbeat carries the pushes it has published. An agent that predates the field
     * reports none, so reconciling against it would close nothing — the same reason as
     * {@link #reportsRunningCommands()}: an empty report must not be read as "the machine has no orphans".
     */
    boolean reportsCompletedTransfers() {
        return capabilities.contains("transfer-reconcile");
    }

    /** Whether this session is the one waiting for that command's answer - the only party that can abort it. */
    boolean isDriving(String commandId) {
        return awaiting.containsKey(commandId);
    }

    /**
     * Whether this session can say the machine is not running that command. False before the first heartbeat:
     * an empty answer and an unanswered question are not the same thing, and only the first entitles a refusal.
     */
    boolean knowsItIsNotRunning(String commandId) {
        List<String> reported = lastReportedRunning;
        return reported != null && !reported.contains(commandId);
    }

    OpaqueBytes challengeWith(OpaqueBytes nonce) {
        outstandingNonce = nonce;
        return nonce;
    }

    OpaqueBytes takeOutstandingNonce() {
        OpaqueBytes nonce = outstandingNonce;
        outstandingNonce = null;
        return nonce;
    }

    public void send(MsgType type, Object body) {
        String frame = codec.encode(ProtocolVersion.CURRENT, type, seq.incrementAndGet(), Instant.now(), body);
        try {
            transport.sendMessage(new TextMessage(frame));
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write to agent " + agent.name(), e);
        }
    }

    void sendError(ErrorCode code, String message) {
        try {
            send(MsgType.ERROR, new ErrorFrame(code, message, null));
        } catch (InvalidFrameException | UncheckedIOException bestEffortFailure) {
            // Nothing left to report to; the caller closes the transport.

            System.getLogger(AgentSession.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    /** One answered Swarm listing: the resource says how to read {@code items}, the id says who asked. */
    public record SwarmListAnswer(String requestId, SwarmResource resource, List<?> items, boolean truncated) {

        public SwarmListAnswer(String requestId, SwarmResource resource, List<?> items) {
            this(requestId, resource, items, false);
        }

        public SwarmListAnswer {
            Objects.requireNonNull(requestId, "requestId");
            Objects.requireNonNull(resource, "resource");
            items = List.copyOf(items);
        }
    }

    /** One answered listing: the resource says how to read {@code items}, the id says who asked. */
    public record DockerListAnswer(String requestId, DockerResource resource, List<?> items, boolean truncated) {

        public DockerListAnswer(String requestId, DockerResource resource, List<?> items) {
            this(requestId, resource, items, false);
        }

        public DockerListAnswer {
            Objects.requireNonNull(requestId, "requestId");
            Objects.requireNonNull(resource, "resource");
            items = List.copyOf(items);
        }
    }

    boolean supportsDocker() {
        return capabilities.contains("docker");
    }

    /**
     * Whether this machine advertised the Swarm frames.
     *
     * <p>The capability says the agent understands the Swarm frames; it says nothing about this machine being a
     * Swarm manager, which is the engine's answer to give.
     */
    boolean supportsSwarm() {
        return capabilities.contains("docker.swarm");
    }

    /** Whether this machine advertised the build session capability. */
    boolean supportsBuild() {
        return capabilities.contains("build");
    }

    /** Whether this runner advertised the SVN build path. */
    boolean supportsSvn() {
        return capabilities.contains("build.svn");
    }

    /** Whether this machine advertised the constant-service supervisor. */
    boolean supportsProcessRun() {
        return capabilities.contains("process.run");
    }

    /** Registers one build before its open frame is sent, so the first chunk cannot race the stage. */
    void stageBuild(String requestId, BuildListener listener) {
        builds.put(requestId, new BuildWaiter(listener));
    }

    /** Drops one build the gateway stopped caring about, without answering the listener that closed it. */
    void abandonBuild(String requestId) {
        builds.remove(requestId);
    }

    /** Chunks are dropped when nobody drives that build: a late frame is not an error, and keeping it would grow a map. */
    void deliverBuildChunk(BuildLogChunk chunk) {
        BuildWaiter waiter = builds.get(chunk.requestId());
        if (waiter != null) {
            waiter.chunk(chunk);
        }
    }

    /** The build ended; the waiter is removed before the listener hears its one terminal. */
    void deliverBuildEnd(BuildEnd end) {
        BuildWaiter waiter = builds.remove(end.requestId());
        if (waiter != null) {
            waiter.ended(end);
        }
    }

    /** Ends one build from this side; the answer says whether this caller was the one that ended it. */
    boolean failBuild(String requestId, String reason) {
        BuildWaiter waiter = builds.remove(requestId);
        if (waiter == null) {
            return false;
        }
        waiter.lost(reason);
        return true;
    }

    /** Registers one SVN poll before its request frame is sent, so the answer cannot race the stage. */
    CompletableFuture<SvnInfoResult> stageSvnInfo(String requestId) {
        return svnInfos.stage(requestId);
    }

    /** Drops one poll the gateway stopped waiting for; a late answer finds nobody and is ignored. */
    void abandonSvnInfo(String requestId) {
        svnInfos.abandon(requestId);
    }

    /** One poll answered; the waiter is removed before the caller hears it. */
    void deliverSvnInfo(SvnInfoResult answer) {
        svnInfos.deliver(answer.requestId(), answer);
    }

    CompletableFuture<DockerListAnswer> stageDocker(String requestId) {
        return dockerFamily.stageDocker(requestId);
    }

    void abandonDocker(String requestId) {
        dockerFamily.abandonDocker(requestId);
    }

    void deliverDocker(DockerListAnswer answer) {
        dockerFamily.deliverDocker(answer);
    }

    void failDocker(String requestId, String reason) {
        dockerFamily.failOne(requestId, reason);
    }

    CompletableFuture<AgentSession.SwarmListAnswer> stageSwarm(String requestId) {
        return dockerFamily.stageSwarm(requestId);
    }

    void abandonSwarm(String requestId) {
        dockerFamily.abandonSwarm(requestId);
    }

    void deliverSwarm(SwarmListAnswer answer) {
        dockerFamily.deliverSwarm(answer);
    }

    /**
     * Fails one Swarm listing with the reason the agent gave.
     *
     * <p>The failure frame is the one Docker already has, so the reason arrives as text; this is where that
     * text becomes a reason the HTTP layer can answer with.
     */
    void failSwarm(String requestId, String reason) {
        dockerFamily.failSwarm(requestId, reason);
    }

    CompletableFuture<SwarmServiceActionResult> stageSwarmAction(String requestId) {
        return dockerFamily.stageSwarmAction(requestId);
    }

    void abandonSwarmAction(String requestId) {
        dockerFamily.abandonSwarmAction(requestId);
    }

    void deliverSwarmAction(SwarmServiceActionResult result) {
        dockerFamily.deliverSwarmAction(result);
    }

    CompletableFuture<SwarmServiceUpsertResult> stageSwarmUpsert(String requestId) {
        return dockerFamily.stageSwarmUpsert(requestId);
    }

    void abandonSwarmUpsert(String requestId) {
        dockerFamily.abandonSwarmUpsert(requestId);
    }

    void deliverSwarmUpsert(SwarmServiceUpsertResult result) {
        dockerFamily.deliverSwarmUpsert(result);
    }

    CompletableFuture<ServiceDefinitionAck> stageServiceDefinition(String requestId) {
        return serviceFamily.stageServiceDefinition(requestId);
    }

    void abandonServiceDefinition(String requestId) {
        serviceFamily.abandonServiceDefinition(requestId);
    }

    void deliverServiceDefinition(ServiceDefinitionAck ack) {
        serviceFamily.deliverServiceDefinition(ack);
    }

    CompletableFuture<ServiceActionResult> stageServiceAction(String requestId) {
        return serviceFamily.stageServiceAction(requestId);
    }

    void abandonServiceAction(String requestId) {
        serviceFamily.abandonServiceAction(requestId);
    }

    void deliverServiceAction(ServiceActionResult result) {
        serviceFamily.deliverServiceAction(result);
    }

    CompletableFuture<ServiceLogResult> stageServiceLog(String requestId) {
        return serviceFamily.stageServiceLog(requestId);
    }

    void abandonServiceLog(String requestId) {
        serviceFamily.abandonServiceLog(requestId);
    }

    void deliverServiceLog(ServiceLogResult result) {
        serviceFamily.deliverServiceLog(result);
    }

    /** Registers one file browse before its request frame is sent, so the answer cannot race the stage. */
    CompletableFuture<FileManageResult> stageFileManage(String requestId) {
        return serviceFamily.stageFileManage(requestId);
    }

    void completeFileManage(FileManageResult result) {
        serviceFamily.completeFileManage(result);
    }

    CompletableFuture<FileWriteResult> stageFileWrite(String requestId) {
        return serviceFamily.stageFileWrite(requestId);
    }

    void completeFileWrite(FileWriteResult result) {
        serviceFamily.completeFileWrite(result);
    }

    CompletableFuture<AgentUpgradeOfferAck> stageUpgradeOffer(String upgradeId) {
        return serviceFamily.stageUpgradeOffer(upgradeId);
    }

    void completeUpgradeOffer(AgentUpgradeOfferAck ack) {
        serviceFamily.completeUpgradeOffer(ack);
    }

    CompletableFuture<AgentUpgradeApplyAck> stageUpgradeApply(String upgradeId) {
        return serviceFamily.stageUpgradeApply(upgradeId);
    }

    void completeUpgradeApply(AgentUpgradeApplyAck ack) {
        serviceFamily.completeUpgradeApply(ack);
    }

    CompletableFuture<AgentUpgradeReport> stageUpgradeReport(String upgradeId) {
        return serviceFamily.stageUpgradeReport(upgradeId);
    }

    void completeUpgradeReport(AgentUpgradeReport report) {
        serviceFamily.completeUpgradeReport(report);
    }

    void abandonUpgrade(String upgradeId) {
        serviceFamily.abandonUpgrade(agent.name(), upgradeId);
    }

    void abandonFileWrite(String requestId) {
        serviceFamily.abandonFileWrite(agent.name(), requestId);
    }

    void abandonFileManage(String requestId) {
        serviceFamily.abandonFileManage(agent.name(), requestId);
    }

    /** Registers one log stream before its open frame is sent, so the first chunk cannot race the stage. */
    public void stageDockerLog(String requestId, DockerLogListener listener) {
        dockerFamily.stageDockerLog(requestId, listener);
    }

    /** Drops one stream the gateway stopped caring about, without answering the listener that closed it. */
    void abandonDockerLog(String requestId) {
        dockerFamily.abandonDockerLog(requestId);
    }

    /** Chunks are dropped when nobody drives that stream: a late frame is not an error, and keeping it would grow a map. */
    void deliverDockerLogChunk(DockerLogChunk chunk) {
        dockerFamily.deliverDockerLogChunk(chunk);
    }

    void deliverDockerLogClose(DockerLogClose close) {
        dockerFamily.deliverDockerLogClose(close);
    }

    /** Ends one stream; the answer says whether this caller was the one that ended it. */
    boolean failDockerLog(String requestId, String reason) {
        return dockerFamily.failDockerLog(requestId, reason);
    }

    /** Registers one exec session before its open frame is sent, so the first output cannot race the stage. */
    public void stageDockerExec(String requestId, DockerExecListener listener) {
        dockerFamily.stageDockerExec(requestId, listener);
    }

    /** Drops one session the gateway stopped caring about, without answering the listener that closed it. */
    void abandonDockerExec(String requestId) {
        dockerFamily.abandonDockerExec(requestId);
    }

    /**
     * Output is dropped when nobody drives that session: a late frame for a terminal the caller closed is not
     * an error, and keeping it would grow a map.
     */
    void deliverDockerExecOutput(DockerExecOutput output) {
        dockerFamily.deliverDockerExecOutput(output);
    }

    /** The process ended; the waiter is removed before the listener hears the one terminal it gets. */
    void deliverDockerExecExit(DockerExecExit exit) {
        dockerFamily.deliverDockerExecExit(exit);
    }

    /** Ends one session; the answer says whether this caller was the one that ended it. */
    boolean failDockerExec(String requestId, String reason) {
        return dockerFamily.failDockerExec(requestId, reason);
    }

    CompletableFuture<DockerPullResult> stageDockerPull(String requestId, Consumer<DockerPullProgress> progress) {
        return dockerFamily.stageDockerPull(requestId, progress);
    }

    void abandonDockerPull(String requestId) {
        dockerFamily.abandonDockerPull(requestId);
    }

    void deliverDockerPull(DockerPullResult result) {
        dockerFamily.deliverDockerPull(result);
    }

    void deliverDockerPullProgress(DockerPullProgress progress) {
        dockerFamily.deliverDockerPullProgress(progress);
    }

    CompletableFuture<DockerImageRemoveResult> stageDockerImageRemove(String requestId) {
        return dockerFamily.stageDockerImageRemove(requestId);
    }

    void abandonDockerImageRemove(String requestId) {
        dockerFamily.abandonDockerImageRemove(requestId);
    }

    void deliverDockerImageRemove(DockerImageRemoveResult result) {
        dockerFamily.deliverDockerImageRemove(result);
    }

    CompletableFuture<DockerActionResult> stageDockerAction(String requestId) {
        return dockerFamily.stageDockerAction(requestId);
    }

    void abandonDockerAction(String requestId) {
        dockerFamily.abandonDockerAction(requestId);
    }

    void deliverDockerAction(DockerActionResult result) {
        dockerFamily.deliverDockerAction(result);
    }

    CompletableFuture<CommandResult> stage(String commandId) {
        synchronized (commandLock) {
            if (state.get() != State.ACTIVE) {
                throw new AgentUnreachableException("agent " + agent.name() + " session is not active");
            }
            CompletableFuture<CommandResult> future = new CompletableFuture<>();
            PendingCommand previous = awaiting.putIfAbsent(commandId, new PendingCommand(future));
            if (previous != null) {
                throw new IllegalStateException("command " + commandId + " is already awaiting a result");
            }
            return future;
        }
    }

    void abandon(String commandId) {
        awaiting.remove(commandId);
    }

    /** Fails every command whose answer died with this transport. Safe to call more than once. */
    void abandonCommands() {
        synchronized (commandLock) {
            AgentUnreachableException gone =
                    new AgentUnreachableException("agent " + agent.name() + " closed its session");
            for (PendingCommand pending : awaiting.values()) {
                pending.answer.completeExceptionally(gone);
            }
            awaiting.clear();
        }
    }

    /**
     * Reads one heartbeat as an answer about the commands this session is still waiting for, and gives up on
     * the ones the machine says it is no longer running. Returns the ids given up on, in the order the map
     * handed them over.
     *
     * <p>Absence alone is not evidence. The agent snapshots the set when it sends, so a dispatch still on the
     * wire is missing from a heartbeat that arrives after the command was staged; and the agent unregisters a
     * command only once its result has been handed to the transport, so an id that finished normally may be
     * absent for the moment before its result is decoded here. Both are one-heartbeat-wide, which is why the
     * verdict needs {@link #IDLE_REPORTS_BEFORE_LOST} consecutive absences and why a report naming the command
     * clears the count rather than merely skipping it.
     *
     * <p>The wait ends with {@link CommandResultLostException}, not with a made-up result: the exit status is
     * gone, and completing the future with a null exit code would say the command was killed.
     */
    public List<String> reconcile(List<String> running) {
        if (!reportsRunningCommands()) {
            return List.of();
        }
        lastReportedRunning = List.copyOf(running);
        abortsSent.retainAll(running);
        List<String> lost = new ArrayList<>();
        for (Map.Entry<String, PendingCommand> entry : awaiting.entrySet()) {
            PendingCommand pending = entry.getValue();
            if (running.contains(entry.getKey())) {
                pending.idleReports.set(0);
                continue;
            }
            if (pending.idleReports.incrementAndGet() < IDLE_REPORTS_BEFORE_LOST) {
                continue;
            }
            if (awaiting.remove(entry.getKey(), pending)) {
                pending.answer.completeExceptionally(new CommandResultLostException(
                        "agent " + agent.name() + " reports it is no longer running command " + entry.getKey()
                                + ", and no result for it arrived; the outcome is lost"));
                lost.add(entry.getKey());
            }
        }
        return List.copyOf(lost);
    }

    /**
     * Sends the abort without touching the parked future: the answer to this command is still the agent's
     * {@code CommandResult}, and it arrives on the normal path with a null exit code. Completing the future here
     * would invent an outcome the machine has not reported yet.
     */
    void sendAbort(String commandId, String reason) {
        sendAbort(commandId, reason, commandId, commandId, 1, commandId, false);
    }

    void sendAbort(
            String commandId,
            String reason,
            String runId,
            String stageRunId,
            int attempt,
            String ackToken,
            boolean ackRequired) {
        send(
                MsgType.COMMAND_ABORT,
                new CommandAbort(commandId, reason, runId, stageRunId, attempt, ackToken, ackRequired));
        abortsSent.add(commandId);
    }

    /**
     * Whether this session already asked for that command to stop. The instance-local path does not consult it:
     * an operator pressing abort twice on the machine that holds the socket means it twice, and the agent's own
     * refusal is the answer.
     *
     * <p>The filed path does, because there nobody is pressing anything - a beat is.
     */
    boolean alreadyAborted(String commandId) {
        return abortsSent.contains(commandId);
    }

    void deliver(CommandOutput output) {
        PendingCommand pending = awaiting.get(output.commandId());
        if (pending != null) {
            pending.output(output);
        }
    }

    void deliver(CommandResult result) {
        PendingCommand pending = awaiting.remove(result.commandId());
        if (pending != null) {
            pending.answer.complete(pending.result(result));
        }
    }

    /**
     * Answers a waiting command with the machine's refusal.
     *
     * <p>The future is completed exceptionally rather than with a made-up result: the caller asked for a
     * command to run and the answer is that it did not run, and the exception is what carries that.
     */
    void deliverRefusal(CommandRefused refusal) {
        PendingCommand pending = awaiting.remove(refusal.commandId());
        if (pending != null) {
            pending.answer.completeExceptionally(new CommandRefusedException(
                    refusal.commandId(), refusal.code(), refusal.field(), refusal.reason()));
        }
    }

    /**
     * Opens the reply queue for a transfer. Called before the first frame goes out, so a peer that answers
     * immediately cannot lose the answer.
     *
     * <p>Sized well above what the protocol can put in flight: a sender keeps four blocks unacknowledged, so
     * six frames is the most one transfer can queue at a time, and {@link #deliverTransfer} would have to
     * drop frames before a driver could ever mistake silence for slowness.
     */
    public BlockingQueue<TransferFrame> transfersFor(String transferId) {
        return transfers.computeIfAbsent(transferId, _ -> new ArrayBlockingQueue<>(64));
    }

    /**
     * Hands one decoded transfer frame to whoever is driving that transfer. Frames about a transfer nobody
     * is driving are dropped: a peer answering a transfer the control plane already gave up on is late, not
     * wrong, and keeping its frames would mean growing a queue per id forever.
     */
    public boolean deliverTransfer(TransferFrame reply) {
        BlockingQueue<TransferFrame> queue = transfers.get(reply.transferId());
        return queue != null && queue.offer(reply);
    }

    public void finishTransfer(String transferId) {
        transfers.remove(transferId);
    }

    /**
     * Marks every transfer still waiting on this session as dead, because no frame for it will ever arrive.
     *
     * <p>A driver cannot be interrupted, and a queue cannot be woken without putting something into it, so the
     * close puts one marker per in-flight transfer in its queue. Otherwise a sender learns its peer vanished
     * only by waiting out a reply deadline — reporting "the machine is slow" for "the machine is gone".
     */
    void abandonTransfers() {
        for (Map.Entry<String, BlockingQueue<TransferFrame>> queue : transfers.entrySet()) {
            queue.getValue().offer(new SessionGone(queue.getKey()));
        }
        transfers.clear();
    }

    /**
     * Ends every Docker waiter on a session that has closed. A listing, an action, a pull and an image removal all
     * wait on a future that only a frame can complete; the socket that would have carried that frame is gone, so
     * leaving them parked reports "the machine is slow" for a machine that is no longer there. The pull's
     * progress sink goes with its future: a cancelled pull that kept receiving ticks would grow a map nobody
     * reads.
     */
    void abandonDocker() {
        DockerRejectedException gone = new DockerRejectedException(
                DockerRejectedException.Reason.SESSION_GONE, "agent " + agent.name() + " closed its session");
        dockerFamily.abandonAll(gone);
        // A build has the same shape and the same sentence: the socket that would have carried its end is
        // gone, and the runner stops the work when it sees the session end.
        builds.values().forEach(waiter -> waiter.lost(BuildRun.RUNNER_LOST));
        builds.clear();
        // A revision poll has no transcript and no row to fall back on: the scheduler must hear that the
        // answer will never arrive, or its scan waits out a deadline for a machine that is no longer there.
        AgentUnreachableException goneSvnInfo = new AgentUnreachableException(
                "runner " + agent.name() + " closed its session before answering svn info");
        svnInfos.failAll(goneSvnInfo);
    }

    /**
     * Ends every service waiter on a session that has closed. A definition ack and an action result travel on the
     * same socket as everything above; parking on them after the close would report a slow machine instead of a
     * machine that is no longer there. The definition row stands either way - the reconcile on the next connect
     * re-delivers it - so the failure is the caller's answer, not a lost write.
     */
    void abandonServices() {
        AgentUnreachableException gone = new AgentUnreachableException("agent " + agent.name() + " closed its session");
        serviceFamily.abandonAll(gone);
    }

    /**
     * Cancels one transfer that this session is driving: wakes whoever is waiting on it and returns whether
     * there was anything to wake.
     *
     * <p>The answer matters. A cancel for an id nobody is driving would otherwise report success while doing
     * nothing, and the caller would have no way to tell "stopped" apart from "that finished an hour ago" —
     * the difference an operator acting on a stuck transfer cares about most.
     *
     * <p>Waking goes through the queue rather than a thread interrupt because the driver is parked in a
     * bounded poll it owns; putting the same frame the peer would send in it means there is one path out of
     * a wait, not two.
     */
    boolean cancelTransfer(String transferId, String reason) {
        BlockingQueue<TransferFrame> queue = transfers.get(transferId);
        return queue != null && queue.offer(new FileCancel(transferId, reason));
    }

    /**
     * Not a frame from the peer: a note to whoever is driving this transfer that the session ended.
     */
    public record SessionGone(String transferId) implements TransferFrame {}

    public void shutdown() {
        if (!state.compareAndSet(State.PENDING, State.CLOSING) && !state.compareAndSet(State.ACTIVE, State.CLOSING)) {
            return;
        }
        abandonCommands();
        abandonTransfers();
        abandonDocker();
        abandonServices();
        state.set(State.CLOSED);
    }

    void closeQuietly() {
        shutdown();
        try {
            transport.close();
        } catch (IOException bestEffortFailure) {
            // Already gone.

            System.getLogger(AgentSession.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    /**
     * Closes with a status that says why, so the agent's own log records a revocation rather than a
     * dropped socket it will try to retry through.
     */
    void closeForPolicyReason(String reason) {
        shutdown();
        try {
            transport.close(CloseStatus.POLICY_VIOLATION.withReason(reason));
        } catch (IOException | IllegalArgumentException e) {
            closeQuietly();
        }
    }
}
