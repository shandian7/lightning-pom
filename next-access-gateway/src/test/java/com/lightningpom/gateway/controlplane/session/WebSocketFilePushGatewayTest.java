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

import static com.lightningpom.core.port.FilePushGateway.FilePush;
import static com.lightningpom.core.port.FilePushGateway.Pushed;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.lightningpom.controlplane.session.ProgressWatch;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.transfer.TransferReconciler;
import com.lightningpom.platform.tck.support.DirectUnitOfWork;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.FileAck;
import com.lightningpom.protocol.FileFinished;
import com.lightningpom.protocol.FileOpenAck;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.OpaqueBytes;
import com.lightningpom.protocol.TransferFrame;
import com.lightningpom.session.DecodedFrame;
import com.lightningpom.session.FrameCodec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentMatchers;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/**
 * The push driver's own branches, witnessed at this module's level. The contract suite drives the same
 * class through two real processes, but its coverage lands in the contract module's report, not here -
 * which is why this package read at 45.5% while the transfer path was among the most exercised in the
 * repository. A scripted agent answers every frame from the sending thread, so no timing is involved.
 *
 * <p>The four cases are the ones a driver can actually lose on: a completed push, a cancel that landed
 * on another instance, a session that ends mid-transfer, and a machine that never advertised files.
 */
class WebSocketFilePushGatewayTest {

    private static final FrameCodec CODEC = new FrameCodec();
    private static final int CHUNK = 8;
    private static final byte[] FILE = "0123456789abcdef01234567".getBytes(StandardCharsets.UTF_8);

    @TempDir
    Path dir;

    @Test
    void aPushSendsEveryMissingBlockWaitsForTheLastAckAndCloses() throws Exception {
        String id = transferId();
        ScriptedAgent agent = new ScriptedAgent(id, List.of("files"));
        agent.replies.add(new FileOpenAck(id, List.of(0, 1, 2)));
        agent.replies.add(new FileAck(id, 2, FILE.length));
        agent.replies.add(FileFinished.succeeded(id));
        Path source = source();

        Pushed pushed = gateway(agent, Optional.empty()).push(agent.record, push(id, source));

        assertEquals(FILE.length, pushed.sizeBytes());
        assertEquals(id, pushed.transferId());
        assertEquals(1, agent.countOf(MsgType.FILE_OPEN), agent.log());
        assertEquals(3, agent.countOf(MsgType.FILE_CHUNK), "one frame per missing block\n" + agent.log());
        assertEquals(1, agent.countOf(MsgType.FILE_CLOSE), agent.log());
        int openAt = agent.sent.indexOf(MsgType.FILE_OPEN.name());
        int closeAt = agent.sent.indexOf(MsgType.FILE_CLOSE.name());
        assertTrue(openAt < closeAt && closeAt < agent.sent.size(), agent.log());
    }

    @Test
    void aCancelWrittenByAnotherInstanceStopsTheDriverWithTheOperatorReason() throws Exception {
        String id = transferId();
        ScriptedAgent agent = new ScriptedAgent(id, List.of("files"));
        agent.replies.add(new FileOpenAck(id, List.of(0, 1, 2)));

        FileTransferRejectedException refusal = assertThrows(
                FileTransferRejectedException.class,
                () -> gateway(agent, Optional.of("the operator pressed stop")).push(agent.record, push(id, source())));

        assertEquals(ErrorCode.CANCELLED, refusal.code());
        assertTrue(refusal.getMessage().contains("the operator pressed stop"), refusal.getMessage());
        assertEquals(0, agent.countOf(MsgType.FILE_CLOSE), "a cancelled push must not tell the peer it finished");
    }

    @Test
    void aSessionThatEndsMidTransferIsReportedAsUnreachableNotAsASlowAgent() throws Exception {
        String id = transferId();
        ScriptedAgent agent = new ScriptedAgent(id, List.of("files"));
        agent.replies.add(new AgentSession.SessionGone(id));

        AgentUnreachableException lost = assertThrows(
                AgentUnreachableException.class,
                () -> gateway(agent, Optional.empty()).push(agent.record, push(id, source())));

        assertTrue(lost.getMessage().contains(id), lost.getMessage());
    }

    @Test
    void aMachineThatNeverAdvertisedFilesIsRefusedBeforeAFrameIsSent() throws Exception {
        String id = transferId();
        ScriptedAgent agent = new ScriptedAgent(id, List.of("exec"));

        FileTransferRejectedException refusal = assertThrows(
                FileTransferRejectedException.class,
                () -> gateway(agent, Optional.empty()).push(agent.record, push(id, source())));

        assertEquals(ErrorCode.NOT_SUPPORTED, refusal.code());
        assertTrue(agent.sent.isEmpty(), "a capability refusal must cost the peer no frame at all");
    }

    /** The ack's hole list is the peer's claim about its disk; an index past the declared size is refused. */
    @Test
    void aMissingBlockPastTheEndIsNeverRead() throws Exception {
        String id = transferId();
        ScriptedAgent agent = new ScriptedAgent(id, List.of("files"));
        // FILE is 24 bytes at 8-byte chunks: blocks 0..2 exist, so index 3 is past the declared size.
        agent.replies.add(new FileOpenAck(id, List.of(3)));

        assertThrows(
                AgentUnreachableException.class,
                () -> gateway(agent, Optional.empty()).push(agent.record, push(id, source())));

        assertEquals(0, agent.countOf(MsgType.FILE_CHUNK), "no chunk may be read from a hole past the end");
    }

    private FilePush push(String id, Path source) {
        OpaqueBytes digest = OpaqueBytes.of(new byte[32]);
        return new FilePush(id, source, "logs", "big.log", FILE.length, digest, false);
    }

    private Path source() throws IOException {
        Path file = dir.resolve("to-push.bin");
        Files.write(file, FILE);
        return file;
    }

    private static String transferId() {
        return UUID.randomUUID().toString();
    }

    private WebSocketFilePushGateway gateway(ScriptedAgent agent, Optional<String> cancel) {
        TransferLedger ledger = mock(TransferLedger.class);
        when(ledger.cancelRequested(any(), any())).thenReturn(cancel);
        when(ledger.progress(any(), any(), ArgumentMatchers.anyLong(), any())).thenReturn(true);
        return new WebSocketFilePushGateway(
                new Registered(agent.session),
                new CancelWatch(ledger),
                new ProgressWatch(ledger),
                CHUNK,
                Duration.ofHours(1));
    }

    /** The handler exists only to answer sessionFor: one path, one session, no registry. */
    private static final class Registered extends AgentSessionHandler {

        private final AgentSession session;

        private Registered(AgentSession session) {
            super(
                    CODEC,
                    null,
                    null,
                    0L,
                    new InMemoryAbortStore(),
                    new InMemoryRunningMirror(),
                    new TransferReconciler(
                            mock(TransferLedger.class), mock(AuditRecorder.class), DirectUnitOfWork.INSTANCE));
            this.session = session;
        }

        @Override
        public Optional<AgentSession> sessionFor(AgentId id) {
            return Optional.of(session);
        }
    }

    /** An authenticated session whose transport injects the scripted replies when FILE_OPEN goes out. */
    private static final class ScriptedAgent {

        private final List<TransferFrame> replies = new ArrayList<>();
        private final List<String> sent = new ArrayList<>();
        private final AgentRecord record;
        private final AgentSession session;

        private ScriptedAgent(String transferId, List<String> capabilities) throws IOException {
            this.record = new AgentRecord(
                    AgentId.random(),
                    TenantId.STANDALONE,
                    "push-test",
                    "key",
                    "1.0.0",
                    Instant.now(),
                    Instant.now(),
                    null);
            WebSocketSession transport = mock(WebSocketSession.class);
            when(transport.isOpen()).thenReturn(true);
            this.session = new AgentSession(CODEC, "push-session-" + transferId, record, transport);
            session.markAuthenticated();
            session.advertise(capabilities);
            doAnswer(call -> {
                        DecodedFrame frame = CODEC.decode(((TextMessage) call.getArgument(0)).getPayload());
                        sent.add(frame.type().name());
                        if (frame.type() == MsgType.FILE_OPEN) {
                            for (TransferFrame reply : replies) {
                                session.deliverTransfer(reply);
                            }
                        }
                        return null;
                    })
                    .when(transport)
                    .sendMessage(any());
        }

        private long countOf(MsgType type) {
            return sent.stream().filter(name -> name.equals(type.name())).count();
        }

        private String log() {
            return String.join("\n", sent);
        }
    }
}
