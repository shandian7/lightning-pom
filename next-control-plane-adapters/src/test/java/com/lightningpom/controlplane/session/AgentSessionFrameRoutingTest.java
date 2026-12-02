package com.lightningpom.controlplane.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lightningpom.controlplane.observation.ControlPlaneMetrics;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.agent.AgentStore;
import com.lightningpom.core.agent.SubjectKind;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.observation.MetricPoint;
import com.lightningpom.core.port.DockerExecListener;
import com.lightningpom.core.port.DockerLogListener;
import com.lightningpom.core.port.DockerRejectedException;
import com.lightningpom.core.port.MetricHistoryStore;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.transfer.TransferReconciler;
import com.lightningpom.credential.Ed25519;
import com.lightningpom.credential.SingleUseNonceStore;
import com.lightningpom.protocol.Base64Bytes;
import com.lightningpom.protocol.Challenge;
import com.lightningpom.protocol.ChallengeAnswer;
import com.lightningpom.protocol.CommandOutput;
import com.lightningpom.protocol.CommandOutputStream;
import com.lightningpom.protocol.CommandResult;
import com.lightningpom.protocol.DockerActionResult;
import com.lightningpom.protocol.DockerContainerAction;
import com.lightningpom.protocol.DockerContainersResult;
import com.lightningpom.protocol.DockerExecExit;
import com.lightningpom.protocol.DockerExecOutput;
import com.lightningpom.protocol.DockerExecStream;
import com.lightningpom.protocol.DockerFailure;
import com.lightningpom.protocol.DockerImageRemoveResult;
import com.lightningpom.protocol.DockerImagesResult;
import com.lightningpom.protocol.DockerLogChunk;
import com.lightningpom.protocol.DockerLogClose;
import com.lightningpom.protocol.DockerLogCloseReason;
import com.lightningpom.protocol.DockerNetworksResult;
import com.lightningpom.protocol.DockerPullProgress;
import com.lightningpom.protocol.DockerPullResult;
import com.lightningpom.protocol.DockerResource;
import com.lightningpom.protocol.DockerVolumesResult;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.ErrorFrame;
import com.lightningpom.protocol.FileAck;
import com.lightningpom.protocol.FileCancel;
import com.lightningpom.protocol.FileChunk;
import com.lightningpom.protocol.FileClose;
import com.lightningpom.protocol.FileFinished;
import com.lightningpom.protocol.FileOpenAck;
import com.lightningpom.protocol.FilePullAvailable;
import com.lightningpom.protocol.Heartbeat;
import com.lightningpom.protocol.Hello;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.NodeMetrics;
import com.lightningpom.protocol.OpaqueBytes;
import com.lightningpom.protocol.ProtocolVersion;
import com.lightningpom.protocol.SvnInfoResult;
import com.lightningpom.protocol.TransferFrame;
import com.lightningpom.session.DecodedFrame;
import com.lightningpom.session.FrameCodec;
import com.lightningpom.tck.support.DirectUnitOfWork;
import java.security.KeyPair;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/**
 * The message pump's routing branches. These were the largest uncovered part of the session package:
 * every answer frame type had a method that no test in this module ever reached, because the contract
 * suite exercises them through a real socket whose coverage lands in a different module's report.
 *
 * <p>Each case stages the waiter a real caller would stage, pumps one encoded frame through the production
 * switch, and asserts the waiter woke - so a frame type that was dropped or routed to the wrong map fails
 * here rather than reporting "the machine is slow" thirty seconds later.
 */
class AgentSessionFrameRoutingTest {

    private static final FrameCodec CODEC = new FrameCodec();
    private static final OpaqueBytes DIGEST = OpaqueBytes.of(new byte[32]);

    @Test
    void everyDockerListingFrameReachesTheWaiterThatStagedItsRequestId() throws Exception {
        Rig rig = new Rig();

        for (DockerResource resource : DockerResource.values()) {
            String id = requestId();
            CompletableFuture<AgentSession.DockerListAnswer> waiter = rig.session.stageDocker(id);
            pump(
                    rig,
                    switch (resource) {
                        case CONTAINERS -> MsgType.DOCKER_CONTAINERS_RESULT;
                        case IMAGES -> MsgType.DOCKER_IMAGES_RESULT;
                        case NETWORKS -> MsgType.DOCKER_NETWORKS_RESULT;
                        case VOLUMES -> MsgType.DOCKER_VOLUMES_RESULT;
                    },
                    listing(resource, id));
            assertEquals(resource, waiter.get(5, TimeUnit.SECONDS).resource(), "resource " + resource);
        }
    }

    @Test
    void actionPullProgressAndImageRemoveAnswersReachTheirOwnWaiters() throws Exception {
        Rig rig = new Rig();

        String actionId = requestId();
        CompletableFuture<DockerActionResult> action = rig.session.stageDockerAction(actionId);
        pump(rig, MsgType.DOCKER_ACTION_RESULT, new DockerActionResult(actionId, DockerContainerAction.START, "c1"));
        assertEquals(actionId, action.get(5, TimeUnit.SECONDS).requestId());

        String pullId = requestId();
        List<DockerPullProgress> ticks = new ArrayList<>();
        CompletableFuture<DockerPullResult> pull = rig.session.stageDockerPull(pullId, ticks::add);
        pump(rig, MsgType.DOCKER_PULL_PROGRESS, new DockerPullProgress(pullId, "pulling", 1, 2));
        pump(rig, MsgType.DOCKER_PULL_RESULT, new DockerPullResult(pullId, "nginx:1.27"));
        assertEquals(1, ticks.size(), "progress is advisory but still has to reach its sink");
        assertEquals(pullId, pull.get(5, TimeUnit.SECONDS).requestId());

        String removeId = requestId();
        CompletableFuture<DockerImageRemoveResult> removed = rig.session.stageDockerImageRemove(removeId);
        pump(rig, MsgType.DOCKER_IMAGE_REMOVE_RESULT, new DockerImageRemoveResult(removeId, "nginx:1.27"));
        assertEquals(removeId, removed.get(5, TimeUnit.SECONDS).requestId());
    }

    @Test
    void aDockerFailureWakesTheWaiterWithTheMachineReason() throws Exception {
        Rig rig = new Rig();
        String id = requestId();
        CompletableFuture<DockerActionResult> action = rig.session.stageDockerAction(id);

        pump(rig, MsgType.DOCKER_FAILED, new DockerFailure(id, "daemon refused"));

        ExecutionException thrown = assertThrows(ExecutionException.class, () -> action.get(5, TimeUnit.SECONDS));
        assertTrue(
                thrown.getCause() instanceof DockerRejectedException rejected
                        && rejected.getMessage().contains("daemon refused"),
                "the reason is the one thing the operator can act on: " + thrown.getCause());
    }

    @Test
    void logChunksAndTheirTerminalReachTheListenerThatStagedTheRequestId() throws Exception {
        Rig rig = new Rig();
        String requestId = requestId();
        RecordingListener listener = new RecordingListener();
        rig.session.stageDockerLog(requestId, listener);

        pump(rig, MsgType.DOCKER_LOG_CHUNK, new DockerLogChunk(requestId, 1, "one\n"));
        pump(rig, MsgType.DOCKER_LOG_CHUNK, new DockerLogChunk(requestId, 2, "two\n"));
        pump(rig, MsgType.DOCKER_LOG_CLOSE, new DockerLogClose(requestId, DockerLogCloseReason.COMPLETED));

        assertEquals(List.of("one\n", "two\n"), listener.chunks);
        assertEquals(
                DockerLogCloseReason.COMPLETED,
                listener.closed.get(5, TimeUnit.SECONDS),
                "the close frame has to reach the listener, not the session's default branch");

        String failedId = requestId();
        RecordingListener failed = new RecordingListener();
        rig.session.stageDockerLog(failedId, failed);
        pump(rig, MsgType.DOCKER_FAILED, new DockerFailure(failedId, "BUSY"));
        assertEquals("BUSY", failed.failed.get(5, TimeUnit.SECONDS), "the shared failure frame must reach a log too");
    }

    @Test
    void execOutputAndItsExitReachTheListenerThatStagedTheRequestId() throws Exception {
        Rig rig = new Rig();
        String requestId = requestId();
        RecordingExec exec = new RecordingExec();
        rig.session.stageDockerExec(requestId, exec);

        pump(rig, MsgType.DOCKER_EXEC_OUTPUT, new DockerExecOutput(requestId, DockerExecStream.STDOUT, "one\n"));
        pump(rig, MsgType.DOCKER_EXEC_OUTPUT, new DockerExecOutput(requestId, DockerExecStream.STDERR, "two\n"));
        pump(rig, MsgType.DOCKER_EXEC_EXIT, new DockerExecExit(requestId, 3));

        assertEquals(List.of("STDOUT:one\n", "STDERR:two\n"), exec.output);
        assertEquals(
                3,
                exec.exit.get(5, TimeUnit.SECONDS),
                "the exit frame has to reach the listener, not the session's default branch");

        String failedId = requestId();
        RecordingExec failed = new RecordingExec();
        rig.session.stageDockerExec(failedId, failed);
        pump(rig, MsgType.DOCKER_FAILED, new DockerFailure(failedId, "BUSY"));
        assertEquals("BUSY", failed.failed.get(5, TimeUnit.SECONDS), "the shared failure frame must reach an exec");
    }

    @Test
    void commandOutputChunksAreAttachedToTheResultInOrder() throws Exception {
        Rig rig = new Rig();
        CompletableFuture<CommandResult> command = rig.session.stage("c-output");
        pump(rig, MsgType.COMMAND_OUTPUT, new CommandOutput("c-output", 1, CommandOutputStream.STDOUT, "one", false));
        pump(rig, MsgType.COMMAND_OUTPUT, new CommandOutput("c-output", 2, CommandOutputStream.STDERR, "two", false));
        pump(
                rig,
                MsgType.COMMAND_OUTPUT,
                new CommandOutput("c-output", 2, CommandOutputStream.STDERR, "duplicate", false));
        pump(rig, MsgType.COMMAND_RESULT, new CommandResult("c-output", 0, DIGEST, 3, DIGEST, 3, false, false, false));

        CommandResult result = command.get(5, TimeUnit.SECONDS);
        assertEquals(
                List.of("one", "two"),
                result.outputs().stream().map(CommandOutput::text).toList());
    }

    @Test
    void commandResultsAndEveryTransferReplyReachTheirWaiters() throws Exception {
        Rig rig = new Rig();

        CompletableFuture<CommandResult> command = rig.session.stage("c-routed");
        pump(rig, MsgType.COMMAND_RESULT, new CommandResult("c-routed", 0, DIGEST, 0, DIGEST, 0, false, false, false));
        assertEquals(0, command.get(5, TimeUnit.SECONDS).exitCode());

        String transfer = requestId();
        BlockingQueue<TransferFrame> replies = rig.session.transfersFor(transfer);
        List<TransferFrame> frames = List.of(
                new FileOpenAck(transfer, List.of(0)),
                new FileAck(transfer, 0, 8),
                new FileChunk(transfer, 0, DIGEST, Base64Bytes.of(new byte[] {1, 2, 3})),
                new FileClose(transfer, 3, DIGEST),
                new FileFinished(transfer, ErrorCode.OK, null),
                new FilePullAvailable(transfer, 3, DIGEST, 8),
                new FileCancel(transfer, "operator stopped"));
        List<MsgType> types = List.of(
                MsgType.FILE_OPEN_ACK,
                MsgType.FILE_ACK,
                MsgType.FILE_CHUNK,
                MsgType.FILE_CLOSE,
                MsgType.FILE_FINISHED,
                MsgType.FILE_PULL_AVAILABLE,
                MsgType.FILE_CANCEL);
        for (int i = 0; i < frames.size(); i++) {
            pump(rig, types.get(i), frames.get(i));
        }
        for (TransferFrame frame : frames) {
            assertEquals(
                    frame.getClass(),
                    replies.poll(1, TimeUnit.SECONDS).getClass(),
                    "every file frame names its transfer and must be routed to the same queue");
        }
    }

    @Test
    void closingTheTransportWakesEveryWaiterAndRemovesTheSession() throws Exception {
        Rig rig = new Rig();
        String transfer = requestId();
        BlockingQueue<TransferFrame> replies = rig.session.transfersFor(transfer);
        CompletableFuture<AgentSession.DockerListAnswer> docker = rig.session.stageDocker(requestId());
        RecordingListener logs = new RecordingListener();
        rig.session.stageDockerLog(requestId(), logs);
        RecordingExec exec = new RecordingExec();
        rig.session.stageDockerExec(requestId(), exec);

        rig.handler.afterConnectionClosed(rig.transport, CloseStatus.NORMAL);

        assertTrue(rig.handler.sessionFor(rig.record.id()).isEmpty(), "the closed session is no longer live");
        assertInstanceOf(AgentSession.SessionGone.class, replies.poll(1, TimeUnit.SECONDS));
        ExecutionException thrown = assertThrows(ExecutionException.class, () -> docker.get(5, TimeUnit.SECONDS));
        assertTrue(
                thrown.getCause() instanceof DockerRejectedException rejected
                        && rejected.reason() == DockerRejectedException.Reason.SESSION_GONE,
                "a parked docker waiter must not wait out its deadline on a socket that is gone");
        assertEquals(
                "SESSION_GONE",
                logs.failed.get(5, TimeUnit.SECONDS),
                "a log listener has no future to wake, so the close has to answer it through the listener");
        assertEquals(
                "SESSION_GONE",
                exec.failed.get(5, TimeUnit.SECONDS),
                "an exec terminal has the same shape: the socket that would carry its exit is gone");
    }

    @Test
    void aSecondAnswerAfterTheHandshakeIsRefusedWithoutTakingDownTheSession() throws Exception {
        Rig rig = new Rig();
        pump(
                rig,
                MsgType.CHALLENGE_ANSWER,
                new ChallengeAnswer("somebody-elses-session", OpaqueBytes.of(new byte[64])));

        DecodedFrame refusal = CODEC.decode(rig.sent.getLast());
        assertEquals(MsgType.ERROR, refusal.type());
        assertEquals(
                ErrorCode.INVALID_REQUEST,
                CODEC.body(refusal, ErrorFrame.class).code(),
                "the nonce was already spent, so this is an out-of-order answer, not a signature failure");
        assertTrue(rig.handler.sessionFor(rig.record.id()).orElseThrow().isAuthenticated());
    }

    private static Object listing(DockerResource resource, String id) {
        return switch (resource) {
            case CONTAINERS -> new DockerContainersResult(id, List.of(), false);
            case IMAGES -> new DockerImagesResult(id, List.of(), false);
            case NETWORKS -> new DockerNetworksResult(id, List.of(), false);
            case VOLUMES -> new DockerVolumesResult(id, List.of(), false);
        };
    }

    private static String requestId() {
        return UUID.randomUUID().toString();
    }

    @Test
    void aNodeMetricsFrameIsAppendedForTheSessionsTenantAndAgent() throws Exception {
        List<String> stored = new ArrayList<>();
        Rig rig = new Rig(new MetricHistoryStore() {
            @Override
            public void appendSample(TenantId tenant, AgentId agent, NodeMetrics sample) {
                stored.add(tenant + "/" + agent + "/" + sample.cpuPercent());
            }

            @Override
            public List<MetricPoint> samples(TenantId tenant, AgentId agent, Instant from, Instant to, int limit) {
                return List.of();
            }

            @Override
            public List<MetricPoint> rollups(TenantId tenant, AgentId agent, Instant from, Instant to, int limit) {
                return List.of();
            }

            @Override
            public boolean claimCleanup(String owner, Instant now, Instant leaseUntil, Instant dueBefore) {
                return false;
            }

            @Override
            public int deleteRawBefore(Instant cutoff) {
                return 0;
            }

            @Override
            public int deleteRollupBefore(Instant cutoff) {
                return 0;
            }

            @Override
            public boolean finishCleanup(String owner, Instant finishedAt) {
                return false;
            }
        });
        NodeMetrics sample = new NodeMetrics(Instant.now(), 17.5, 1.0, 0.5, 0.25, 1024, 512, 2048, 1024, 3);

        pump(rig, MsgType.NODE_METRICS, sample);

        assertEquals(
                List.of(TenantId.STANDALONE + "/" + rig.record.id() + "/17.5"),
                stored,
                "the sample is stored under the handshake's tenant and machine, not under a client-supplied id");
    }

    private static void pump(Rig rig, MsgType type, Object body) {
        rig.handler.handleTextMessage(
                rig.transport, new TextMessage(CODEC.encode(ProtocolVersion.CURRENT, type, 1, Instant.now(), body)));
    }

    private static final class RecordingListener implements DockerLogListener {

        private final List<String> chunks = new CopyOnWriteArrayList<>();
        private final CompletableFuture<DockerLogCloseReason> closed = new CompletableFuture<>();
        private final CompletableFuture<String> failed = new CompletableFuture<>();

        @Override
        public void chunk(String text) {
            chunks.add(text);
        }

        @Override
        public void closed(DockerLogCloseReason reason) {
            closed.complete(reason);
        }

        @Override
        public void failed(String reason) {
            failed.complete(reason);
        }
    }

    private static final class RecordingExec implements DockerExecListener {

        private final List<String> output = new CopyOnWriteArrayList<>();
        private final CompletableFuture<Integer> exit = new CompletableFuture<>();
        private final CompletableFuture<String> failed = new CompletableFuture<>();

        @Override
        public void output(DockerExecStream stream, String text) {
            output.add(stream + ":" + text);
        }

        @Override
        public void exit(int exitCode) {
            exit.complete(exitCode);
        }

        @Override
        public void failed(String reason) {
            failed.complete(reason);
        }
    }

    /** A completed handshake: the frame switch only routes answers on an authenticated session. */
    @Test
    void aRunnerSocketAnswersItsHeartbeatAndNothingElse() throws Exception {
        Rig rig = new Rig(SubjectKind.RUNNER);
        assertTrue(rig.session.isAuthenticated(), "the runner's handshake completes like an agent's");

        pump(rig, MsgType.HEARTBEAT, new Heartbeat(1_000, ProtocolVersion.CURRENT, List.of(), List.of()));
        Heartbeat echo = CODEC.body(CODEC.decode(rig.sent.getLast()), Heartbeat.class);
        assertEquals(1_000, echo.uptimeMillis(), "the heartbeat echo still proves the session is served");

        String before = Integer.toString(rig.sent.size());
        pump(
                rig,
                MsgType.COMMAND_RESULT,
                new CommandResult(
                        "c-1",
                        0,
                        OpaqueBytes.of(new byte[32]),
                        1,
                        OpaqueBytes.of(new byte[32]),
                        2,
                        false,
                        false,
                        false));
        ErrorFrame refused = CODEC.body(CODEC.decode(rig.sent.getLast()), ErrorFrame.class);
        assertEquals(MsgType.ERROR, CODEC.decode(rig.sent.getLast()).type());
        assertEquals(ErrorCode.NOT_SUPPORTED, refused.code());
        assertTrue(refused.message().contains("its build answers and its file replies only"));
        assertEquals(before, Integer.toString(rig.sent.size() - 1), "one refusal frame, nothing else");
    }

    /**
     * A runner that serves file roots answers a pull with these frames. Reading them as agent-only closed the
     * session mid-pull, which failed the stage as ARTIFACT_UNAVAILABLE even though the build had succeeded.
     */
    @Test
    void aRunnerFileReplyIsNotAProtocolViolation() throws Exception {
        Rig rig = new Rig(SubjectKind.RUNNER);
        int before = rig.sent.size();

        pump(rig, MsgType.FILE_PULL_AVAILABLE, new FilePullAvailable("t-1", 16, OpaqueBytes.of(new byte[32]), 8));

        assertEquals(before, rig.sent.size(), "a file reply is routed, not refused");
    }

    @Test
    void aRunnerSvnInfoAnswerReachesItsWaiter() throws Exception {
        Rig rig = new Rig(SubjectKind.RUNNER);
        String id = requestId();
        CompletableFuture<SvnInfoResult> waiter = rig.session.stageSvnInfo(id);

        pump(rig, MsgType.SVN_INFO_RESULT, SvnInfoResult.answered(id, "42"));

        assertEquals("42", waiter.get(5, TimeUnit.SECONDS).revision());
    }

    @Test
    void anAgentSocketIsUntouchedByTheRunnerGuard() throws Exception {
        Rig rig = new Rig();
        String id = requestId();
        CompletableFuture<AgentSession.DockerListAnswer> waiter = rig.session.stageDocker(id);
        pump(rig, MsgType.DOCKER_CONTAINERS_RESULT, listing(DockerResource.CONTAINERS, id));
        waiter.get(5, TimeUnit.SECONDS);
    }

    private static final class Rig {

        private final List<String> sent = new ArrayList<>();
        private final AgentRecord record;
        private final WebSocketSession transport;
        private final AgentSessionHandler handler;
        private final AgentSession session;

        private Rig() throws Exception {
            this(SubjectKind.AGENT);
        }

        private Rig(MetricHistoryStore history) throws Exception {
            this(SubjectKind.AGENT, history);
        }

        private Rig(SubjectKind kind) throws Exception {
            this(kind, MetricHistoryStore.disabled());
        }

        private Rig(SubjectKind kind, MetricHistoryStore history) throws Exception {
            KeyPair pair = Ed25519.generate();
            this.record = new AgentRecord(
                    AgentId.random(),
                    TenantId.STANDALONE,
                    "routing-box",
                    Ed25519.encode(pair.getPublic()).toHex(),
                    "1.0.0",
                    Instant.now(),
                    Instant.now(),
                    null,
                    kind);
            this.transport = mock(WebSocketSession.class);
            when(transport.isOpen()).thenReturn(true);
            doAnswer(call -> {
                        sent.add(((TextMessage) call.getArgument(0)).getPayload());
                        return null;
                    })
                    .when(transport)
                    .sendMessage(any());
            this.handler = new AgentSessionHandler(
                    CODEC,
                    storeFor(record),
                    new SingleUseNonceStore(),
                    15_000,
                    new InMemoryAbortStore(),
                    new InMemoryRunningMirror(),
                    new TransferReconciler(
                            mock(TransferLedger.class), mock(AuditRecorder.class), DirectUnitOfWork.INSTANCE),
                    ControlPlaneMetrics.unrecorded(),
                    history);

            pump(
                    this,
                    MsgType.HELLO,
                    new Hello(
                            ProtocolVersion.CURRENT,
                            record.name(),
                            Ed25519.encode(pair.getPublic()),
                            "1.0.0",
                            List.of("exec", "heartbeat", "docker", "files")));
            Challenge asked = CODEC.body(CODEC.decode(sent.getLast()), Challenge.class);
            pump(
                    this,
                    MsgType.CHALLENGE_ANSWER,
                    new ChallengeAnswer(
                            asked.sessionId(),
                            Ed25519.sign(pair.getPrivate(), Ed25519.signingInput(asked.sessionId(), asked.nonce()))));
            this.session = handler.sessionFor(record.id()).orElseThrow();
            assertTrue(session.isAuthenticated(), "the handshake did not complete");
        }

        private static AgentStore storeFor(AgentRecord record) {
            return new AgentStore() {
                @Override
                public void save(AgentRecord agent) {
                    throw new UnsupportedOperationException("this test enrolls nothing");
                }

                @Override
                public Optional<AgentRecord> findById(TenantId tenant, AgentId id) {
                    return Optional.of(record);
                }

                @Override
                public Optional<AgentRecord> findByName(TenantId tenant, String name) {
                    return Optional.of(record);
                }

                @Override
                public List<AgentRecord> list(TenantId tenant) {
                    return List.of(record);
                }

                @Override
                public void markSeen(TenantId tenant, AgentId id, Instant seenAt) {}

                @Override
                public void markRevoked(TenantId tenant, AgentId id, Instant revokedAt) {
                    throw new UnsupportedOperationException("this test revokes nothing");
                }

                @Override
                public void markRunningCommandsAdvertised(TenantId tenant, AgentId id) {}

                @Override
                public boolean runningCommandsAdvertised(TenantId tenant, AgentId id) {
                    return false;
                }

                @Override
                public Optional<AgentRecord> findByPublicKey(String publicKeyHex) {
                    return publicKeyHex.equals(record.publicKey()) ? Optional.of(record) : Optional.empty();
                }

                @Override
                public List<AgentRecord> listRunners(TenantId tenant) {
                    return List.of();
                }
            };
        }
    }
}
