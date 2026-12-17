package com.lightningpom.controlplane.session;

import com.lightningpom.controlplane.logging.LogLabels;
import com.lightningpom.controlplane.observation.ControlPlaneMetrics;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.alert.AlertSnapshot.AgentResource;
import com.lightningpom.core.port.AgentSessionRegistry;
import com.lightningpom.core.port.AgentUpgradeReports;
import com.lightningpom.core.port.CommandAbortStore;
import com.lightningpom.core.port.MetricHistoryStore;
import com.lightningpom.core.port.RunningCommandStore;
import com.lightningpom.core.transfer.TransferReconciler;
import com.lightningpom.credential.Ed25519;
import com.lightningpom.credential.SingleUseNonceStore;
import com.lightningpom.protocol.AgentUpgradeProgress;
import com.lightningpom.protocol.AgentUpgradeReport;
import com.lightningpom.protocol.Challenge;
import com.lightningpom.protocol.ChallengeAnswer;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.ErrorFrame;
import com.lightningpom.protocol.Heartbeat;
import com.lightningpom.protocol.Hello;
import com.lightningpom.protocol.HelloAck;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.NodeMetrics;
import com.lightningpom.protocol.OpaqueBytes;
import com.lightningpom.protocol.ProtocolVersion;
import com.lightningpom.protocol.ServiceDefinitionFrame;
import com.lightningpom.protocol.ServiceDesiredStateFrame;
import com.lightningpom.protocol.StageActivity;
import com.lightningpom.protocol.StageActivityAck;
import com.lightningpom.protocol.StageExitAck;
import com.lightningpom.session.DecodedFrame;
import com.lightningpom.session.FrameCodec;
import com.lightningpom.session.InvalidFrameException;
import com.lightningpom.session.UnknownFrameTypeException;
import jakarta.websocket.Session;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.ToDoubleFunction;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.adapter.NativeWebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

/**
 * The agent-facing handshake and message pump.
 *
 * <p>Identity is the presented public key, never a name or an id claimed by the connecting process.
 * Knowing the key is not enough: the agent must also sign a fresh single-use nonce, which is what
 * stops a captured HELLO from being replayed by someone who only copied the public key.
 *
 * <p>A heartbeat updates the agent's last-seen row: one write per interval per machine, worth it because a
 * stale "last seen" is a lie about the fleet, the first thing an operator reads. Heartbeats are never
 * appended to the audit chain: liveness is state, not an event someone caused.
 */
public class AgentSessionHandler extends TextWebSocketHandler {

    static final long CHALLENGE_TTL_SECONDS = 30;

    /**
     * How many handshakes may be waiting for their answers at once. A fleet re-handshakes in ones and
     * twos, so a hundred is already a machine doing something unusual; a number in the hundreds is
     * somebody opening connections to never answer them, which is exactly the load this cap exists to
     * refuse. Real agents reconnect and get a slot back as soon as one frees.
     */
    static final int MAX_PENDING_HANDSHAKES = 200;

    /**
     * How long a session may sit between HELLO and its answer before the sweep retires it. Twice the
     * challenge TTL: a peer that meant to answer had two full lifetimes of the nonce to do it in.
     */
    static final long PENDING_HANDSHAKE_TTL_SECONDS = 2 * CHALLENGE_TTL_SECONDS;

    /**
     * The most agent transports this instance will hold open, authenticated or not. The pending-handshake cap
     * alone is not a connection cap: a peer that never sends a HELLO never enters {@code byTransport}, so a
     * script full of silent sockets would be invisible to it and paid for in file descriptors. Sized far above
     * any fleet an instance serves — an agent dials one long-lived socket — so a legitimate reconnect never
     * meets it, while a machine that would notice this many sockets has a number to look at.
     */
    static final int MAX_OPEN_CONNECTIONS = 2048;

    /**
     * How long a transport may stay silent before it has authenticated. The challenge itself is good for
     * {@link #CHALLENGE_TTL_SECONDS}, so one idle timeout covers the whole pre-authentication conversation
     * with room to spare — a peer that means to answer has the nonce lifetime, and one that only opened a
     * socket does not keep it until the sweep notices.
     */
    static final long PRE_AUTH_IDLE_TIMEOUT_MILLIS = 60_000;

    /**
     * The floor under an authenticated transport's idle window. The heartbeat interval is configurable and a
     * deployment may set it very small; a window of one interval would treat a single late beat as a dead
     * machine. Three intervals of slack is the same budget the command deadline gives a slow peer, and the
     * floor keeps a tightly-configured fleet from closing sockets faster than any heartbeat can defend.
     */
    static final long MIN_AUTHENTICATED_IDLE_TIMEOUT_MILLIS = 30_000;

    /** Heartbeat intervals an authenticated transport may miss before the container calls it dead. */
    static final int AUTHENTICATED_IDLE_TIMEOUT_HEARTBEATS = 3;

    private static final System.Logger LOG = System.getLogger(AgentSessionHandler.class.getName());
    private final AgentFrameReplies replies = new AgentFrameReplies(this);

    final FrameCodec codec;
    private final AgentStore agents;
    private final SingleUseNonceStore nonces;
    private final long heartbeatIntervalMillis;

    /** Optional because the handler predates upgrades and tests build it directly; production wires it. */
    AgentUpgradeReports upgradeReports = new AgentUpgradeReports() {
        @Override
        public void report(AgentRecord agent, AgentUpgradeReport report) {}

        @Override
        public void progress(AgentRecord agent, AgentUpgradeProgress progress) {}

        @Override
        public void versionSeen(AgentRecord agent, String version) {}
    };

    private final CommandAbortStore aborts;
    private final RunningCommandStore running;
    private final TransferReconciler transferReconciler;
    private final ControlPlaneMetrics metrics;
    private final MetricHistoryStore metricHistory;
    private final AgentSessionRegistry registry;
    volatile ServiceSessionListener serviceListener = ServiceSessionListener.disabled();
    private final List<BiConsumer<AgentRecord, StageExitAck>> stageExitAcks = new CopyOnWriteArrayList<>();
    private final List<Consumer<AgentRecord>> agentReconnects = new CopyOnWriteArrayList<>();
    /**
     * The activity-report listeners. A function rather than a consumer because the runner is owed an
     * acknowledgement: the report is only useful if the platform says it read it, including the empty one.
     */
    private final List<BiFunction<AgentRecord, StageActivity, StageActivityAck>> stageActivities =
            new CopyOnWriteArrayList<>();

    private final Map<AgentId, AgentSession> byAgent = new ConcurrentHashMap<>();
    private final Map<AgentId, Set<AgentSession>> pendingByAgent = new ConcurrentHashMap<>();
    final Map<WebSocketSession, AgentSession> byTransport = new ConcurrentHashMap<>();

    /**
     * Every transport the container has opened on this endpoint, before any frame has been read. The cap is
     * checked here rather than on HELLO because a socket that never speaks still costs the operating system a
     * descriptor; a set that only grows until close is what lets the cap be a statement about the process
     * rather than about the handshake backlog.
     */
    private final Set<WebSocketSession> openTransports = ConcurrentHashMap.newKeySet();

    /** The shape the tests were built against: the counters exist, but their registry is unrecorded. */
    public AgentSessionHandler(
            FrameCodec codec,
            AgentStore agents,
            SingleUseNonceStore nonces,
            long heartbeatIntervalMillis,
            CommandAbortStore aborts,
            RunningCommandStore running,
            TransferReconciler transferReconciler) {
        this(
                codec,
                agents,
                nonces,
                heartbeatIntervalMillis,
                aborts,
                running,
                transferReconciler,
                ControlPlaneMetrics.unrecorded(),
                MetricHistoryStore.disabled());
    }

    public AgentSessionHandler(
            FrameCodec codec,
            AgentStore agents,
            SingleUseNonceStore nonces,
            long heartbeatIntervalMillis,
            CommandAbortStore aborts,
            RunningCommandStore running,
            TransferReconciler transferReconciler,
            ControlPlaneMetrics metrics) {
        this(
                codec,
                agents,
                nonces,
                heartbeatIntervalMillis,
                aborts,
                running,
                transferReconciler,
                metrics,
                MetricHistoryStore.disabled());
    }

    public AgentSessionHandler(
            FrameCodec codec,
            AgentStore agents,
            SingleUseNonceStore nonces,
            long heartbeatIntervalMillis,
            CommandAbortStore aborts,
            RunningCommandStore running,
            TransferReconciler transferReconciler,
            ControlPlaneMetrics metrics,
            MetricHistoryStore metricHistory) {
        this(
                codec,
                agents,
                nonces,
                heartbeatIntervalMillis,
                aborts,
                running,
                transferReconciler,
                metrics,
                metricHistory,
                new LocalAgentSessionRegistry(agents));
    }

    public AgentSessionHandler(
            FrameCodec codec,
            AgentStore agents,
            SingleUseNonceStore nonces,
            long heartbeatIntervalMillis,
            CommandAbortStore aborts,
            RunningCommandStore running,
            TransferReconciler transferReconciler,
            ControlPlaneMetrics metrics,
            MetricHistoryStore metricHistory,
            AgentSessionRegistry registry) {
        this.codec = codec;
        this.agents = agents;
        this.nonces = nonces;
        this.heartbeatIntervalMillis = heartbeatIntervalMillis;
        this.aborts = aborts;
        this.running = running;
        this.transferReconciler = transferReconciler;
        this.metrics = Objects.requireNonNull(metrics, "metrics");
        this.metricHistory = Objects.requireNonNull(metricHistory, "metricHistory");
        this.registry = Objects.requireNonNull(registry, "registry");
    }

    /** Persists cancellation confirmations on any control-plane instance that receives the frame. */
    public void stageExitAcks(BiConsumer<AgentRecord, StageExitAck> consumer) {
        stageExitAcks.add(Objects.requireNonNull(consumer, "consumer"));
    }

    /** 认证成功后立即触发领域对账，让恢复留下的未确认取消在重连时继续收敛。 */
    public void agentReconnects(Consumer<AgentRecord> consumer) {
        agentReconnects.add(Objects.requireNonNull(consumer, "consumer"));
    }

    /** Wires the runner's own activity reports; unset, every report is acknowledged with a neutral answer. */
    public void stageActivities(BiFunction<AgentRecord, StageActivity, StageActivityAck> listener) {
        stageActivities.add(Objects.requireNonNull(listener, "listener"));
    }

    /** Wires the service-domain reconcile/mirror hooks; unset, the handler neither reconciles nor mirrors. */
    public void serviceListener(ServiceSessionListener listener) {
        this.serviceListener = Objects.requireNonNull(listener, "listener");
    }

    /**
     * Admits one transport, or refuses it when this instance is already holding the ceiling.
     *
     * <p>This runs before the first frame, the only moment a socket that never intends to handshake can be
     * told apart from one that has not started yet, and the only moment refusing it is cheap. The
     * pre-authentication idle timeout is applied here; {@link #answer} applies the authenticated one later.
     */
    @Override
    public void afterConnectionEstablished(WebSocketSession transport) {
        if (openTransports.size() >= MAX_OPEN_CONNECTIONS) {
            // Only the count is logged: the transport id is assigned by the container and its remote address is
            // an unauthenticated peer's own claim, so neither belongs in an operator-facing line about a cap.
            LOG.log(
                    System.Logger.Level.WARNING,
                    "refusing an agent transport: " + openTransports.size() + " connections are already open ("
                            + MAX_OPEN_CONNECTIONS + " allowed)");
            closeRejected(transport);
            return;
        }
        openTransports.add(transport);
        applyIdleTimeout(transport, PRE_AUTH_IDLE_TIMEOUT_MILLIS);
    }

    /**
     * The idle window an authenticated transport gets: enough missed heartbeats to survive a pause, with a
     * floor that keeps a short configured interval from closing a healthy socket between two beats.
     */
    private long authenticatedIdleTimeoutMillis() {
        return Math.max(
                AUTHENTICATED_IDLE_TIMEOUT_HEARTBEATS * heartbeatIntervalMillis, MIN_AUTHENTICATED_IDLE_TIMEOUT_MILLIS);
    }

    /**
     * Applies an idle timeout to the native session behind the Spring adapter.
     *
     * <p>{@link WebSocketSession} itself has no idle setting; the value belongs to the container's session,
     * which a native adapter exposes. Without one — a test stand-in, or an adapter that has not attached its
     * session yet — the container's default stays, still bounded by the caps and deadlines; a debug line is enough.
     */
    private void applyIdleTimeout(WebSocketSession transport, long millis) {
        try {
            if (transport instanceof NativeWebSocketSession adapter
                    && adapter.getNativeSession() instanceof Session nativeSession) {
                nativeSession.setMaxIdleTimeout(millis);
            }
        } catch (UnsupportedOperationException | IllegalStateException _) {
            LOG.log(
                    System.Logger.Level.DEBUG,
                    () -> "could not set the transport idle timeout to " + millis + " ms on this transport");
        }
    }

    @Override
    protected void handleTextMessage(WebSocketSession transport, TextMessage message) {
        DecodedFrame frame = decodeOrReject(transport, message);
        if (frame == null) {
            return;
        }
        try {
            if (rejectsRunnerFrame(transport, frame)) {
                return;
            }
            dispatch(transport, frame);
        } catch (InvalidFrameException malformedBody) {
            // The envelope was readable, but one reply body could not become its record. That is a frame
            // problem, not a session problem: drop this frame and keep the handshake and every in-flight
            // conversation. A malformed COMMAND_RESULT must not abort the machine's other commands, builds
            // and transfers.
            metrics.frameIgnored("malformed-body");
            AgentSession session = byTransport.get(transport);
            String peer = session == null
                    ? "an unauthenticated transport"
                    : "agent " + session.agent().id();
            LOG.log(
                    System.Logger.Level.WARNING,
                    "dropping a malformed " + frame.type() + " frame from " + peer + ": " + malformedBody.getMessage(),
                    malformedBody);
        }
    }

    /** Decodes the envelope, ignoring an unknown append-only type and rejecting a malformed envelope. */
    private DecodedFrame decodeOrReject(WebSocketSession transport, TextMessage message) {
        try {
            return codec.decode(message.getPayload());
        } catch (UnknownFrameTypeException unknown) {
            // Append-only: the peer speaks a newer protocol or a later slice, and this build has no branch
            // for the code. Skipping one frame is the contract; closing the socket would take every command,
            // build, transfer and terminal session on the machine down with it.
            metrics.frameIgnored("unknown-type");
            LOG.log(
                    System.Logger.Level.DEBUG,
                    () -> "ignoring a frame of unknown message type " + unknown.code() + " from an agent transport");
            return null;
        } catch (InvalidFrameException malformedEnvelope) {
            // The envelope itself is unusable: no type, no sequence, no version. There is nothing to skip
            // and nothing to correlate, so this stays the protocol violation that answers ERROR and closes.
            reject(transport, ErrorCode.INVALID_REQUEST, malformedEnvelope.getMessage());
            return null;
        }
    }

    /**
     * Refuses a runner frame outside the runner's conversations.
     *
     * <p>A build runner shares the handshake and speaks two conversations: its heartbeat, and the build
     * session's answers (M7-4/M7-5). Every other frame type is an agent answering a request only an agent was
     * sent, so a runner sending one is either a bug in the runner or somebody probing with a runner's identity
     * - both answer as unsupported.
     */
    private boolean rejectsRunnerFrame(WebSocketSession transport, DecodedFrame frame) {
        AgentSession known = byTransport.get(transport);
        if (known != null
                && known.isAuthenticated()
                && known.agent().kind() == SubjectKind.RUNNER
                && !runnerMaySpeak(frame.type())) {
            rejectSession(
                    known,
                    ErrorCode.NOT_SUPPORTED,
                    "a build runner speaks the handshake, the heartbeat, its build answers and its file"
                            + " replies only");
            return true;
        }
        return false;
    }

    private void dispatch(WebSocketSession transport, DecodedFrame frame) {
        switch (frame.type()) {
            case HELLO -> hello(transport, frame);
            case CHALLENGE_ANSWER -> answer(transport, frame);
            case HEARTBEAT -> heartbeat(transport, frame);
            case NODE_METRICS -> nodeMetrics(transport, frame);
            case COMMAND_RESULT -> replies.result(transport, frame);
            case COMMAND_REFUSED -> replies.refused(transport, frame);
            case COMMAND_OUTPUT -> replies.output(transport, frame);
            case DOCKER_CONTAINERS_RESULT, DOCKER_IMAGES_RESULT, DOCKER_NETWORKS_RESULT, DOCKER_VOLUMES_RESULT ->
                replies.dockerResult(transport, frame);
            case SWARM_NODES_RESULT, SWARM_SERVICES_RESULT, SWARM_TASKS_RESULT -> replies.swarmResult(transport, frame);
            case SWARM_SERVICE_ACTION_RESULT -> replies.swarmActionResult(transport, frame);
            case SWARM_SERVICE_UPSERT_RESULT -> replies.swarmUpsertResult(transport, frame);
            case DOCKER_ACTION_RESULT -> replies.dockerAction(transport, frame);
            case DOCKER_PULL_PROGRESS -> replies.dockerPullProgress(transport, frame);
            case DOCKER_PULL_RESULT -> replies.dockerPullResult(transport, frame);
            case DOCKER_IMAGE_REMOVE_RESULT -> replies.dockerImageRemoveResult(transport, frame);
            case DOCKER_LOG_CHUNK, SWARM_LOG_CHUNK -> replies.dockerLogChunk(transport, frame);
            case DOCKER_LOG_CLOSE, SWARM_LOG_CLOSE -> replies.dockerLogClose(transport, frame);
            case DOCKER_EXEC_OUTPUT -> replies.dockerExecOutput(transport, frame);
            case DOCKER_EXEC_EXIT -> replies.dockerExecExit(transport, frame);
            case BUILD_LOG_CHUNK -> replies.buildLogChunk(transport, frame);
            case BUILD_END -> replies.buildEnd(transport, frame);
            case STAGE_EXIT_ACK -> stageExitAck(transport, frame);
            case STAGE_ACTIVITY -> stageActivity(transport, frame);
            case SVN_INFO_RESULT -> replies.svnInfoResult(transport, frame);
            case SERVICE_DEFINITION_ACK, SERVICE_ACTION_RESULT, SERVICE_LOG_RESULT, SERVICE_RUNTIME ->
                replies.serviceReply(transport, frame);
            case FILE_MANAGE_RESULT -> replies.fileManageReply(transport, frame);
            case FILE_WRITE_RESULT -> replies.fileWriteReply(transport, frame);
            case AGENT_UPGRADE_OFFER_ACK -> replies.upgradeOfferReply(transport, frame);
            case AGENT_UPGRADE_APPLY_ACK -> replies.upgradeApplyReply(transport, frame);
            case AGENT_UPGRADE_REPORT -> replies.upgradeReportReply(transport, frame);
            case AGENT_UPGRADE_PROGRESS -> replies.upgradeProgressReply(transport, frame);
            case DOCKER_FAILED -> replies.dockerFailed(transport, frame);
            case FILE_OPEN_ACK,
                    FILE_ACK,
                    FILE_FINISHED,
                    FILE_CHUNK,
                    FILE_CLOSE,
                    FILE_PULL_AVAILABLE,
                    FILE_CANCEL,
                    FILE_DELETE_RESULT -> replies.transferReply(transport, frame);
            case ERROR -> replies.error(transport, frame);
            default ->
                reject(
                        transport,
                        ErrorCode.INVALID_REQUEST,
                        "control plane does not accept " + frame.type() + " on this endpoint");
        }
    }

    private void stageExitAck(WebSocketSession transport, DecodedFrame frame) {
        AgentSession session = byTransport.get(transport);
        if (session == null || !session.isAuthenticated()) {
            reject(transport, ErrorCode.UNAUTHORIZED, "stage exit ack before authentication");
            return;
        }
        StageExitAck ack = codec.body(frame, StageExitAck.class);
        for (BiConsumer<AgentRecord, StageExitAck> consumer : stageExitAcks) {
            consumer.accept(session.agent(), ack);
        }
    }

    /**
     * One machine's report of what it is still executing.
     *
     * <p>The answer is mandatory even when no domain listens: the runner needs to know the platform read the
     * report, and an empty report acknowledged as {@code idle} is the only statement that a later silence can
     * be measured against. A listener that fails answers with the neutral acknowledgement rather than closing
     * a healthy session - a reconciliation bug must not look like a protocol violation.
     */
    private void stageActivity(WebSocketSession transport, DecodedFrame frame) {
        AgentSession session = byTransport.get(transport);
        if (session == null || !session.isAuthenticated()) {
            reject(transport, ErrorCode.UNAUTHORIZED, "stage activity arrives only after the handshake");
            return;
        }
        StageActivity activity = codec.body(frame, StageActivity.class);
        StageActivityAck ack = new StageActivityAck(
                activity.activityId(),
                activity.stages().size(),
                0,
                activity.stages().isEmpty(),
                List.of());
        for (BiFunction<AgentRecord, StageActivity, StageActivityAck> listener : stageActivities) {
            try {
                ack = listener.apply(session.agent(), activity);
            } catch (RuntimeException e) {
                LOG.log(
                        System.Logger.Level.WARNING,
                        "stage activity reconciliation failed for agent "
                                + session.agent().id(),
                        e);
            }
        }
        try {
            session.send(MsgType.STAGE_ACTIVITY_ACK, ack);
        } catch (RuntimeException e) {
            // The socket is on its way out; the next beat repeats the same facts.
            LOG.log(System.Logger.Level.DEBUG, "could not acknowledge a stage activity report", e);
        }
    }

    private void nodeMetrics(WebSocketSession transport, DecodedFrame frame) {
        AgentSession session = byTransport.get(transport);
        if (session == null || !session.isAuthenticated()) {
            reject(transport, ErrorCode.UNAUTHORIZED, "node metrics arrive only after the handshake");
            return;
        }
        NodeMetrics sample = codec.body(frame, NodeMetrics.class);
        session.recordMetrics(sample);
        // A sample that cannot be kept is a missing point on a chart, not a reason to drop a healthy
        // session: the live read has already been updated, and the next sample arrives in 30 seconds.
        try {
            metricHistory.appendSample(session.agent().tenant(), session.agent().id(), sample);
        } catch (RuntimeException notKept) {
            LOG.log(
                    System.Logger.Level.WARNING,
                    "metric sample from agent " + session.agent().id() + " was not stored",
                    notKept);
        }
    }

    /**
     * The latest sample per requested agent in one tenant. An agent with no sample is absent from the list; the
     * resource predicate turns that absence into UNKNOWN rather than a fabricated zero.
     */
    public List<AgentResource> agentResources(TenantId tenant, List<UUID> agentIds) {
        Set<UUID> wanted = new HashSet<>(agentIds);
        return byAgent.values().stream()
                .filter(AgentSession::isAuthenticated)
                .filter(session -> session.agent().tenant().equals(tenant))
                .filter(session -> wanted.contains(session.agent().id().value()))
                .map(session -> {
                    NodeMetrics metrics = session.latestMetrics();
                    return metrics == null
                            ? null
                            : new AgentResource(
                                    session.agent().id().value(),
                                    metrics.sampledAt(),
                                    metrics.cpuPercent(),
                                    metrics.memoryTotalBytes() == 0
                                            ? 0
                                            : (double) metrics.memoryUsedBytes() / metrics.memoryTotalBytes(),
                                    metrics.diskTotalBytes() == 0
                                            ? 0
                                            : (double) metrics.diskUsedBytes() / metrics.diskTotalBytes(),
                                    metrics.load1(),
                                    metrics.processCount());
                })
                .filter(Objects::nonNull)
                .toList();
    }

    /** The average CPU across sessions that have a sample; NaN when none has one, never zero. */
    public double averageCpuPercent() {
        return average(NodeMetrics::cpuPercent);
    }

    public double averageMemoryUsedRatio() {
        return average(metrics -> metrics.memoryTotalBytes() == 0
                ? Double.NaN
                : (double) metrics.memoryUsedBytes() / metrics.memoryTotalBytes());
    }

    public double averageDiskUsedRatio() {
        return average(metrics -> metrics.diskTotalBytes() == 0
                ? Double.NaN
                : (double) metrics.diskUsedBytes() / metrics.diskTotalBytes());
    }

    public double averageLoad1() {
        return average(NodeMetrics::load1);
    }

    public double averageProcessCount() {
        return average(metrics -> metrics.processCount());
    }

    /** How many connected sessions have ever sent a sample; the gauges above are NaN while this is zero. */
    public long metricsSamples() {
        return byAgent.values().stream()
                .map(AgentSession::latestMetrics)
                .filter(Objects::nonNull)
                .count();
    }

    private double average(ToDoubleFunction<NodeMetrics> field) {
        OptionalDouble value = byAgent.values().stream()
                .map(AgentSession::latestMetrics)
                .filter(Objects::nonNull)
                .mapToDouble(field)
                .filter(Double::isFinite)
                .average();
        return value.orElse(Double.NaN);
    }

    private void hello(WebSocketSession transport, DecodedFrame frame) {
        Hello hello = codec.body(frame, Hello.class);
        if (!admitHello(transport, hello)) {
            return;
        }
        Optional<AgentRecord> known = agents.findByPublicKey(hello.publicKey().toHex());
        if (known.isEmpty()) {
            reject(transport, ErrorCode.UNAUTHORIZED, "no agent is enrolled with that key");
            return;
        }
        if (known.get().isRevoked()) {
            reject(transport, ErrorCode.UNAUTHORIZED, "agent " + known.get().name() + " is revoked");
            return;
        }
        openHandshake(transport, hello, known.get());
    }

    /** Protocol, one-handshake-per-connection, stale-session sweep and the pending-handshake cap. */
    private boolean admitHello(WebSocketSession transport, Hello hello) {
        if (!ProtocolVersion.CURRENT.isCompatibleWith(hello.protocolVersion())) {
            reject(
                    transport,
                    ErrorCode.UNSUPPORTED_PROTOCOL_VERSION,
                    "agent asks for " + hello.protocolVersion() + ", server speaks " + ProtocolVersion.CURRENT);
            return false;
        }
        if (byTransport.containsKey(transport)) {
            // One handshake per connection. Without this, a peer that hellos in a loop takes a nonce out of
            // the store on every frame while never intending to answer any of them, which is the cheapest
            // possible way to keep the store saturated for everyone else.
            reject(transport, ErrorCode.INVALID_REQUEST, "this connection already has a handshake");
            return false;
        }
        retireHandshakesThatNeverAnswered();
        long waiting = byTransport.values().stream()
                .filter(session -> !session.isAuthenticated())
                .count();
        if (waiting >= MAX_PENDING_HANDSHAKES) {
            reject(
                    transport,
                    ErrorCode.RATE_LIMITED,
                    waiting + " handshakes are already waiting for their answers; retry shortly");
            return false;
        }
        return true;
    }

    private void openHandshake(WebSocketSession transport, Hello hello, AgentRecord known) {
        AgentSession session = new AgentSession(codec, UUID.randomUUID().toString(), known, transport);
        session.advertise(hello.capabilities());
        session.declareVersion(hello.agentVersion());

        Instant now = Instant.now();
        OpaqueBytes nonce = nonces.issue(session.sessionId(), now);
        if (nonce == null) {
            // The store is full of challenges nobody redeemed. Answering with an error frame and closing
            // beats what an exception out of here did: an internal-error teardown with nothing to retry
            // on, for the machine that was innocent in all of this.
            session.sendError(ErrorCode.RATE_LIMITED, "the challenge store is saturated; hello again in a moment");
            session.closeQuietly();
            return;
        }
        long revocationEpoch = agents.revocationEpoch(known.tenant(), known.id());
        Optional<AgentSessionRegistry.Registration> registration;
        try {
            registration = registry.registerPending(
                    known.tenant(),
                    known.id(),
                    session.sessionId(),
                    registry.ownerInstanceId(),
                    revocationEpoch,
                    now,
                    Duration.ofSeconds(PENDING_HANDSHAKE_TTL_SECONDS));
        } catch (RuntimeException _) {
            session.closeQuietly();
            reject(transport, ErrorCode.INTERNAL, "cannot register the agent session");
            return;
        }
        if (registration.isEmpty()) {
            reject(transport, ErrorCode.UNAUTHORIZED, "agent enrollment changed during handshake");
            return;
        }
        session.route(registration.get().route());
        addPending(session);
        Optional<AgentRecord> stillActive = agents.findById(known.tenant(), known.id());
        if (stillActive.isEmpty() || stillActive.get().isRevoked()) {
            cleanupSession(session);
            session.closeQuietly();
            reject(transport, ErrorCode.UNAUTHORIZED, "agent was revoked during handshake");
            return;
        }
        byTransport.put(transport, session);
        session.challengeWith(nonce);
        session.send(
                MsgType.CHALLENGE,
                new Challenge(session.sessionId(), nonce, now.getEpochSecond() + CHALLENGE_TTL_SECONDS));
    }

    /**
     * Closes the sessions that were challenged and never answered, and returns the connections they
     * squatted to the pool. Runs on the hello path rather than a timer: a fleet that is handshaking
     * normally sweeps for free, and the only load that would fill the pool with silent peers is the load
     * this sweep exists to undo.
     */
    private void retireHandshakesThatNeverAnswered() {
        Instant staleBefore = Instant.now().minusSeconds(PENDING_HANDSHAKE_TTL_SECONDS);
        for (Map.Entry<WebSocketSession, AgentSession> entry : byTransport.entrySet()) {
            AgentSession session = entry.getValue();
            if (session.isAuthenticated() || session.createdAt().isAfter(staleBefore)) {
                continue;
            }
            if (byTransport.remove(entry.getKey(), session)) {
                cleanupSession(session);
                session.closeQuietly();
            }
        }
    }

    private void answer(WebSocketSession transport, DecodedFrame frame) {
        AgentSession session = byTransport.get(transport);
        if (session == null) {
            reject(transport, ErrorCode.INVALID_REQUEST, "no handshake in progress");
            return;
        }
        if (!verifyAnswer(transport, session, frame)) {
            return;
        }
        if (!activateSession(transport, session)) {
            return;
        }
        session.send(
                MsgType.HELLO_ACK,
                new HelloAck(
                        ProtocolVersion.CURRENT,
                        session.sessionId(),
                        session.agent().id().toString(),
                        heartbeatIntervalMillis));
    }

    /** Takes the single-use nonce and verifies the session-bound signature; a failure rejects the session. */
    private boolean verifyAnswer(WebSocketSession transport, AgentSession session, DecodedFrame frame) {
        OpaqueBytes nonce = session.takeOutstandingNonce();
        if (nonce == null) {
            if (session.isAuthenticated()) {
                session.sendError(ErrorCode.INVALID_REQUEST, "no challenge outstanding");
                return false;
            }
            rejectSession(session, ErrorCode.INVALID_REQUEST, "no challenge outstanding");
            return false;
        }
        ChallengeAnswer answer = codec.body(frame, ChallengeAnswer.class);
        if (!answer.sessionId().equals(session.sessionId())) {
            rejectSession(session, ErrorCode.UNAUTHORIZED, "answer bound to another session");
            return false;
        }
        if (!nonces.redeem(session.sessionId(), nonce, Instant.now(), CHALLENGE_TTL_SECONDS)) {
            rejectSession(session, ErrorCode.UNAUTHORIZED, "challenge expired or already used");
            return false;
        }
        boolean signatureOk = Ed25519.verify(
                OpaqueBytes.fromHex(session.agent().publicKey()),
                answer.signature(),
                Ed25519.signingInput(session.sessionId(), nonce));
        if (!signatureOk) {
            rejectSession(session, ErrorCode.UNAUTHORIZED, "signature does not match the enrolled key");
            return false;
        }
        return true;
    }

    /** Activates the verified session in the registry, observes the reconnect and announces it to listeners. */
    private boolean activateSession(WebSocketSession transport, AgentSession session) {
        if (!session.tryActivate()) {
            rejectSession(session, ErrorCode.UNAUTHORIZED, "session closed before authentication completed");
            return false;
        }
        AgentSessionRegistry.Route route = session.route();
        Instant now = Instant.now();
        Instant leaseUntil = now.plusMillis(authenticatedIdleTimeoutMillis());
        boolean activated;
        try {
            activated = registry.activate(
                    route.tenant(),
                    route.agent(),
                    route.sessionId(),
                    route.ownerInstanceId(),
                    route.generation(),
                    route.revocationEpoch(),
                    now,
                    session.helloVersion(),
                    session.reportsRunningCommands(),
                    leaseUntil);
        } catch (RuntimeException _) {
            cleanupSession(session);
            session.closeQuietly();
            reject(transport, ErrorCode.INTERNAL, "cannot activate the agent session");
            return false;
        }
        if (!activated) {
            cleanupSession(session);
            session.closeQuietly();
            reject(transport, ErrorCode.UNAUTHORIZED, "agent was revoked or its session was replaced");
            return false;
        }
        // The connection has proven who is behind it, so it earns the heartbeat-shaped window instead of the
        // handshake one: a verified agent is expected to keep beating, and a beat is what resets this clock.
        applyIdleTimeout(transport, authenticatedIdleTimeoutMillis());
        removePending(session);
        AgentSession previous = byAgent.put(session.agent().id(), session);
        if (previous != null && previous != session) {
            cleanupSession(previous);
            previous.closeQuietly();
        }
        try {
            upgradeReports.versionSeen(session.agent(), session.helloVersion());
        } catch (RuntimeException observationFailed) {
            LOG.log(
                    System.Logger.Level.WARNING,
                    "authenticated agent version could not be observed",
                    observationFailed);
        }
        // The service domain catches up off the reader thread: re-delivering definitions waits for acks, and a
        // handshake that blocked on them would stall every frame behind it. No-op unless a listener is wired.
        serviceListener.authenticated(session.agent().tenant(), session.agent().id());
        for (Consumer<AgentRecord> consumer : agentReconnects) {
            try {
                consumer.accept(session.agent());
            } catch (RuntimeException reconciliationFailed) {
                LOG.log(
                        System.Logger.Level.WARNING,
                        "authenticated agent domain reconciliation failed",
                        reconciliationFailed);
            }
        }
        return true;
    }

    private void heartbeat(WebSocketSession transport, DecodedFrame frame) {
        AgentSession session = byTransport.get(transport);
        if (session == null || !session.isAuthenticated()) {
            reject(transport, ErrorCode.UNAUTHORIZED, "heartbeat before authentication");
            return;
        }
        Heartbeat beat = codec.body(frame, Heartbeat.class);
        // The list is an answer about work this instance asked for: a command the machine says it is no
        // longer running has no result coming, so the parked dispatch is given up on rather than left to
        // report "the machine is slow" when its own deadline expires. Agents that never advertised the
        // report are left on that deadline (AgentSession.reconcile).
        session.reconcile(beat.runningCommands());
        deliverFiledAborts(session, beat.runningCommands());
        // Mirrored for the other instances to read. Gated on the same advertisement as reconciliation,
        // because an agent that predates the field reports an empty list every beat and mirroring that
        // would say the machine is idle when it only never learned to say otherwise.
        if (session.reportsRunningCommands()) {
            Instant at = Instant.now();
            running.report(session.agent().tenant(), session.agent().id(), beat.runningCommands(), at);
            // Aging the mirror on a beat, not on a timer: rows for a machine that stopped beating outright are
            // the only ones the set-difference above cannot reach, and any live agent's beat prunes them
            // fleet-wide. A fleet with no beats at all has nobody to read the list either.
            running.collect(at, RunningCommandStore.REPORT_KEEP);
        }
        // Close pushes the machine says it published but whose driver died before the terminal. Gated on the
        // same advertisement as the command mirror: an agent that predates the field reports none, and
        // reconciling that would close nothing rather than guessing the machine has no orphans.
        if (session.reportsCompletedTransfers()) {
            transferReconciler.reconcile(
                    session.agent().tenant(), session.agent().id(), beat.completedTransfers(), Instant.now());
        }
        AgentRecord agent = session.agent();
        AgentSessionRegistry.Route route = session.route();
        Instant now = Instant.now();
        boolean alive;
        try {
            alive = registry.heartbeat(
                    route.tenant(),
                    route.agent(),
                    route.sessionId(),
                    route.ownerInstanceId(),
                    route.generation(),
                    route.revocationEpoch(),
                    now,
                    now.plusMillis(authenticatedIdleTimeoutMillis()));
        } catch (RuntimeException _) {
            session.closeForPolicyReason("session state unavailable");
            return;
        }
        if (!alive) {
            session.closeForPolicyReason("session revoked or replaced");
            return;
        }
        session.send(
                MsgType.HEARTBEAT,
                new Heartbeat(
                        beat.uptimeMillis(),
                        beat.agentProtocolVersion(),
                        beat.runningCommands(),
                        beat.completedTransfers()));
    }

    /**
     * Sends the stop instructions this machine's own report makes due, one frame per command it says it is
     * running and an operator has filed against.
     *
     * <p>The trigger is the reported list rather than this session's own waiting map, and that difference is
     * the whole point: a command whose result frame was lost stops being awaited while the process keeps
     * running on the customer's machine. Reading only {@code isDriving} would leave such a command unreachable
     * — the documented limit of aborting without a ledger. The machine's report is the broader question.
     *
     * <p>An agent that never advertised the capability is skipped rather than sent a frame it would ignore,
     * because silence would then look like delivery. Filing is allowed on any instance; only this one knows
     * what its peer advertised.
     */
    private void deliverFiledAborts(AgentSession session, List<String> running) {
        if (running.isEmpty() || !session.supportsCommandAbort()) {
            return;
        }
        TenantId tenant = session.agent().tenant();
        for (String commandId : running) {
            if (commandId.length() > CommandAbortStore.MAX_COMMAND_ID_CHARS) {
                continue;
            }
            if (session.alreadyAborted(commandId)) {
                continue;
            }
            aborts.find(tenant, commandId)
                    // Only a pending row is a request still to honour. A delivered one stays as evidence, and
                    // without this filter every later heartbeat would send the same stop again.
                    .filter(filed -> filed.state() == CommandAbortStore.InstructionState.PENDING)
                    .ifPresent(filed -> {
                        // Sent first, then marked: losing the mark leaves a row another instance may consume
                        // and send twice, which an agent answers with its own "no running command" refusal.
                        // Marking first would let a failed send take the instruction with it, and the
                        // operator's request would vanish without anything ever reaching the machine.
                        if (filed.ackRequired()) {
                            session.sendAbort(
                                    commandId,
                                    filed.reason(),
                                    filed.runId(),
                                    filed.stageRunId(),
                                    filed.attempt(),
                                    filed.ackToken(),
                                    true);
                        } else {
                            session.sendAbort(commandId, filed.reason());
                        }
                        aborts.markDelivered(tenant, commandId, Instant.now());
                    });
        }
    }

    /** Wired by the upgrade configuration; the no-op default keeps direct constructions valid. */
    public void setUpgradeReports(AgentUpgradeReports reports) {
        this.upgradeReports = reports;
    }

    /** M14-3's sender seam: the two control-plane frames are named here so the discriminator has both ends. */
    void sendServiceDefinition(AgentSession session, ServiceDefinitionFrame frame) {
        session.send(MsgType.SERVICE_DEFINITION, frame);
    }

    void sendServiceDesiredState(AgentSession session, ServiceDesiredStateFrame frame) {
        session.send(MsgType.SERVICE_DESIRED_STATE, frame);
    }

    public Optional<AgentSession> sessionFor(AgentId id) {
        return Optional.ofNullable(byAgent.get(id));
    }

    /** Authenticated sessions this instance is holding; read by the {@code lightningpom.agent.sessions.active} gauge. */
    public int activeSessionCount() {
        return byAgent.size();
    }

    /**
     * Transports the container has opened on this endpoint, including the ones still handshaking. This is the
     * map's own size rather than a counter kept beside it, so the gauge cannot drift from the cap's answer.
     */
    public int openConnectionCount() {
        return openTransports.size();
    }

    @Override
    public void afterConnectionClosed(WebSocketSession transport, CloseStatus status) {
        // The slot is returned before anything else: the close hook is the only place that sees every
        // connection end, including the ones that never got as far as HELLO, and a set that missed one would
        // take the cap down permanently with it.
        openTransports.remove(transport);
        AgentSession session = byTransport.remove(transport);
        if (session != null) {
            cleanupSession(session);
            session.shutdown();
        }
        // A silent close is the one event an operator cannot reconstruct from the chain: the machine
        // simply stops answering, and the next thing anybody sees is a timeout on a command that will
        // never arrive. One structured line per close is enough for a log-based alert to count agents
        // dropping off, without inventing a second source of truth about who is connected.
        String agent = session == null ? "unauthenticated" : session.agent().name();
        boolean authenticated = session != null && session.isAuthenticated();
        System.getLogger(AgentSessionHandler.class.getName())
                .log(
                        System.Logger.Level.WARNING,
                        "AGENT_SESSION_CLOSED agent=" + LogLabels.safe(agent)
                                + " status=" + status.getCode()
                                + " authenticated=" + authenticated
                                + " reason="
                                + LogLabels.safe(status.getReason()));
        // The same fact as the line above, in a shape a monitor can scrape. The log keeps the peer's own
        // reason text; the meter tags only the close code and whether the peer had authenticated, because a
        // free-text tag would let a peer mint meters.
        metrics.sessionClosed(status.getCode(), authenticated);
    }

    /**
     * Closes every live and pending session standing in {@code tenant}, with the reason carried on the close
     * frame. Used when the tenant is suspended: the command sockets must stop with it, not drift until their
     * own heartbeat gap. Closing the transport drives the usual {@link #afterConnectionClosed} cleanup, so
     * the slot maps shrink here rather than by a second bookkeeping path.
     */
    public void closeTenant(TenantId tenant, String reason) {
        byAgent.forEach((_id, session) -> {
            if (session.agent().tenant().equals(tenant)) {
                session.closeForPolicyReason(reason);
            }
        });
        pendingByAgent.forEach((_id, sessions) -> sessions.forEach(session -> {
            if (session.agent().tenant().equals(tenant)) {
                session.closeForPolicyReason(reason);
            }
        }));
    }

    void reject(WebSocketSession transport, ErrorCode code, String reason) {
        try {
            transport.sendMessage(new TextMessage(codec.encode(
                    ProtocolVersion.CURRENT, MsgType.ERROR, 0, Instant.now(), new ErrorFrame(code, reason, null))));
            transport.close(CloseStatus.NOT_ACCEPTABLE);
        } catch (IOException | InvalidFrameException _) {
            closeQuietly(transport);
        }
    }

    /**
     * The frames a build runner may speak: its heartbeat, the build session's answers, and the replies of
     * the file roots it serves. A release pulling an artifact is answered with exactly those file frames, so
     * leaving them out of this set closed the session in the middle of the pull and failed the stage as
     * {@code ARTIFACT_UNAVAILABLE}. Request frames ({@code FILE_PULL_REQUEST}, {@code FILE_OPEN}, ...) stay
     * agent-side: a runner never dials one.
     */
    private static boolean runnerMaySpeak(MsgType type) {
        return switch (type) {
            case HEARTBEAT,
                    BUILD_LOG_CHUNK,
                    BUILD_END,
                    STAGE_EXIT_ACK,
                    STAGE_ACTIVITY,
                    SVN_INFO_RESULT,
                    FILE_PULL_AVAILABLE,
                    FILE_CHUNK,
                    FILE_CLOSE,
                    FILE_FINISHED,
                    FILE_MANAGE_RESULT,
                    FILE_WRITE_RESULT,
                    FILE_DELETE_RESULT -> true;
            default -> false;
        };
    }

    private void rejectSession(AgentSession session, ErrorCode code, String reason) {
        session.sendError(code, reason);
        cleanupSession(session);
        session.closeQuietly();
    }

    private void addPending(AgentSession session) {
        pendingByAgent
                .computeIfAbsent(session.agent().id(), _ -> ConcurrentHashMap.newKeySet())
                .add(session);
    }

    private void removePending(AgentSession session) {
        Set<AgentSession> pending = pendingByAgent.get(session.agent().id());
        if (pending != null) {
            pending.remove(session);
            if (pending.isEmpty()) {
                pendingByAgent.remove(session.agent().id(), pending);
            }
        }
    }

    private void cleanupSession(AgentSession session) {
        byAgent.remove(session.agent().id(), session);
        removePending(session);
        AgentSessionRegistry.Route route = session.route();
        if (route != null) {
            try {
                registry.close(
                        route.tenant(), route.agent(), route.sessionId(), route.ownerInstanceId(), route.generation());
            } catch (RuntimeException closeFailed) {
                LOG.log(System.Logger.Level.WARNING, "could not close the shared agent-session route", closeFailed);
            }
        }
    }

    /** All local pending and active sockets for one agent, used by revocation. */
    public List<AgentSession> sessionsForAgent(AgentId id) {
        List<AgentSession> sessions = new ArrayList<>();
        AgentSession active = byAgent.get(id);
        if (active != null) {
            sessions.add(active);
        }
        Set<AgentSession> pending = pendingByAgent.get(id);
        if (pending != null) {
            sessions.addAll(pending);
        }
        return List.copyOf(sessions);
    }

    public void disconnectLocal(AgentId id, String reason) {
        for (AgentSession session : sessionsForAgent(id)) {
            cleanupSession(session);
            session.closeForPolicyReason(reason);
        }
    }

    public void disconnectLocal(AgentId id, String sessionId, long generation, String reason) {
        for (AgentSession session : sessionsForAgent(id)) {
            AgentSessionRegistry.Route route = session.route();
            if (route != null && route.sessionId().equals(sessionId) && route.generation() == generation) {
                cleanupSession(session);
                session.closeForPolicyReason(reason);
            }
        }
    }

    private static void closeQuietly(WebSocketSession transport) {
        try {
            transport.close();
        } catch (IOException bestEffortFailure) {
            // already closed

            System.getLogger(AgentSessionHandler.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    /** Refuses a transport that was never admitted, saying why with the one status a refusal uses. */
    private static void closeRejected(WebSocketSession transport) {
        try {
            transport.close(CloseStatus.NOT_ACCEPTABLE);
        } catch (IOException _) {
            closeQuietly(transport);
        }
    }
}
