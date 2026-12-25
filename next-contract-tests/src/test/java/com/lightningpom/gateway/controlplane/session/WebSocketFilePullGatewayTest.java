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

import static com.lightningpom.core.port.FilePullGateway.FilePull;
import static com.lightningpom.core.port.FilePullGateway.Pulled;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import com.lightningpom.controlplane.session.ProgressWatch;
import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.audit.AuditRecorder;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.core.transfer.TransferReconciler;
import com.lightningpom.platform.tck.support.DirectUnitOfWork;
import com.lightningpom.protocol.Base64Bytes;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.FileChunk;
import com.lightningpom.protocol.FileClose;
import com.lightningpom.protocol.FilePullAvailable;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.OpaqueBytes;
import com.lightningpom.protocol.TransferFrame;
import com.lightningpom.session.FrameCodec;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Principal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpHeaders;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketExtension;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;

/**
 * The control plane as the receiving half of a pull, driven frame by frame against a session whose transport
 * is a stand-in.
 *
 * <p>Why this exists: the assertions that guard "a pull which failed leaves nothing behind" live in the
 * contract book, and every one of them reads the filesystem <em>after</em> the terminal frame reaches the
 * test. They are sound for exactly one reason — this gateway finishes its disk work before it answers — and
 * that order was checked by nothing until now. Swapping the two statements would keep every contract test
 * green while the answer started arriving ahead of the delete it reports.
 *
 * <p>So the transport samples the spool at the instant each frame leaves. That is the only moment the order
 * is observable from here, and the samples for the earlier frames carry the premise: if the probe could not
 * have seen a half-file, "gone by the answer" would prove nothing.
 */
class WebSocketFilePullGatewayTest {

    private static final FrameCodec CODEC = new FrameCodec();
    /** The receiver's smallest legal block: a 40-byte file is one short block at this geometry. */
    private static final int CHUNK = 4096;

    private static final byte[] FILE = "0123456789abcdef0123456789abcdef01234567".getBytes(StandardCharsets.UTF_8);
    private static final OpaqueBytes DIGEST = FileChunk.digestOf(FILE);

    @TempDir
    Path dir;

    /**
     * A pull that completes: the destination holds the verified bytes, and the spool's half-file is already
     * renamed away, before the success frame tells the agent it may consider the transfer done.
     */
    @Test
    void aPulledFileIsPublishedBeforeTheAnswerThatSaysItLanded() throws Exception {
        String id = UUID.randomUUID().toString();
        ScriptedAgent agent = new ScriptedAgent(id);
        agent.replies.add(new FilePullAvailable(id, FILE.length, DIGEST, CHUNK));
        for (int index = 0; index * CHUNK < FILE.length; index++) {
            byte[] block = slice(index);
            agent.replies.add(new FileChunk(id, index, FileChunk.digestOf(block), Base64Bytes.of(block)));
        }
        agent.replies.add(new FileClose(id, FILE.length, DIGEST));

        WebSocketFilePullGateway gateway = gateway(agent.session, agent.transport, Map.of());
        Pulled pulled = gateway.pull(agent.record, new FilePull(id, "logs", "big.log", agent.destination()));

        assertEquals(FILE.length, pulled.sizeBytes(), "the pull reported the bytes it received");
        assertTrue(
                agent.saw("FILE_ACK partial=true"),
                "the premise: a half-file existed to be renamed,"
                        + " so the answer below is a claim about a delete rather than about nothing\n" + agent.log());
        assertEquals(1, agent.countOf("FILE_FINISHED"), "a completed pull answers once\n" + agent.log());
        assertEquals(
                "FILE_FINISHED partial=false sidecar=false file=true",
                agent.first("FILE_FINISHED"),
                "the agent was told the file had landed while this instance still held the partial that was"
                        + " supposed to have been renamed away, or before the destination existed at all - a"
                        + " caller that opens its own file on hearing this frame would be racing a rename");
    }

    /**
     * The same order on the way out, reached the way a cluster reaches it: another instance writes the
     * instruction on the shared row, and this driver notices it between blocks. The half-file assembled here
     * has to be gone before the refusal is answered.
     */
    @Test
    void aPullSomebodyStoppedIsAnsweredOnlyAfterTheSpoolHoldsNoHalfFile() throws Exception {
        String id = UUID.randomUUID().toString();
        ScriptedAgent agent = new ScriptedAgent(id);
        agent.replies.add(new FilePullAvailable(id, FILE.length, DIGEST, CHUNK));
        byte[] first = slice(0);
        agent.replies.add(new FileChunk(id, 0, FileChunk.digestOf(first), Base64Bytes.of(first)));

        WebSocketFilePullGateway gateway = gateway(agent.session, agent.transport, Map.of(id, "not this one"));
        FileTransferRejectedException refusal = assertThrows(
                FileTransferRejectedException.class,
                () -> gateway.pull(agent.record, new FilePull(id, "logs", "big.log", agent.destination())));

        assertEquals(
                "not this one",
                refusal.getMessage(),
                "the stopper's own words are what the caller hears, not a timeout invented here");
        assertTrue(
                agent.saw("FILE_ACK partial=true"),
                "the premise: blocks had arrived, so this side really" + " had something to throw away\n"
                        + agent.log());
        assertEquals(1, agent.countOf("FILE_FINISHED"), "the refusal is answered once\n" + agent.log());
        assertEquals(
                "FILE_FINISHED partial=false sidecar=false file=false",
                agent.first("FILE_FINISHED"),
                "the refusal went out while this instance still held the half-file the peer was told was"
                        + " forgotten - whoever reads the spool after hearing this is racing a delete");
    }

    /**
     * The size is the agent's declaration, so the ceiling can only be applied after the answer and before the
     * partial exists. A file this deployment will never carry must not be spooled first and refused later: the
     * refusal has to be cheap, and the answer has to say which number was too large.
     */
    @Test
    void aFileLargerThanTheCeilingIsRefusedBeforeTheSpoolHoldsAnything() throws Exception {
        String id = UUID.randomUUID().toString();
        ScriptedAgent agent = new ScriptedAgent(id);
        agent.replies.add(new FilePullAvailable(id, FILE.length, DIGEST, CHUNK));

        WebSocketFilePullGateway gateway = gateway(agent.session, agent.transport, Map.of(), FILE.length - 1);
        FileTransferRejectedException refusal = assertThrows(
                FileTransferRejectedException.class,
                () -> gateway.pull(agent.record, new FilePull(id, "logs", "big.log", agent.destination())));

        assertEquals(ErrorCode.TOO_LARGE, refusal.code(), "a size is answered as a size");
        assertTrue(refusal.getMessage().contains(Long.toString(FILE.length)), refusal.getMessage());
        assertEquals(0, agent.countOf("FILE_ACK"), "no block was ever asked for\n" + agent.log());
        assertEquals(
                "FILE_FINISHED partial=false sidecar=false file=false",
                agent.first("FILE_FINISHED"),
                "the refusal is answered after nothing was created, so the peer is told the truth\n" + agent.log());
        assertFalse(Files.exists(spoolDirectory().resolve(id + ".partial")));
        assertFalse(Files.exists(spoolDirectory().resolve(id + ".meta")));
        assertFalse(Files.exists(agent.destination()));
    }

    private Path spoolDirectory() {
        return dir.resolve("spool");
    }

    /**
     * The gateway and its two watches, against a ledger that only answers what these two paths ask. The row
     * itself is not under test here; the cancel is delivered as if another instance had left it — and only
     * once this side has a half-file to lose, which is the shape of a stop asked for mid-transfer rather
     * than before it began.
     */
    private WebSocketFilePullGateway gateway(
            AgentSession session, RecordingTransport transport, Map<String, String> cancels) {
        return gateway(session, transport, cancels, 1L << 20);
    }

    private WebSocketFilePullGateway gateway(
            AgentSession session, RecordingTransport transport, Map<String, String> cancels, long maxFileBytes) {
        TransferSpool spool = new TransferSpool(spoolDirectory());
        StoppedRows ledger = new StoppedRows(cancels, spool.directory().resolve(transport.transferId + ".partial"));
        return new WebSocketFilePullGateway(
                new Registered(session),
                spool,
                new CancelWatch(ledger),
                new ProgressWatch(ledger),
                CHUNK,
                Duration.ofHours(1),
                Duration.ofSeconds(5),
                maxFileBytes);
    }

    private static byte[] slice(int index) {
        int from = index * CHUNK;
        return Arrays.copyOfRange(FILE, from, Math.min(from + CHUNK, FILE.length));
    }

    /**
     * One machine's worth of the other end: an authenticated session advertising files, and a transport that
     * answers a pull request with whatever frames the test scripted.
     */
    private final class ScriptedAgent {

        private final List<TransferFrame> replies = new ArrayList<>();
        private final List<String> frames = Collections.synchronizedList(new ArrayList<>());
        private final AgentRecord record;
        private final RecordingTransport transport = new RecordingTransport();
        private final AgentSession session;

        private ScriptedAgent(String transferId) {
            this.record = new AgentRecord(
                    AgentId.random(),
                    TenantId.STANDALONE,
                    "pull-test",
                    "key",
                    "1.0.0",
                    Instant.now(),
                    Instant.now(),
                    null);
            this.session = new AgentSession(CODEC, "pull-session", record, transport);
            this.session.markAuthenticated();
            this.session.advertise(List.of("files"));
            this.transport.session = this.session;
            this.transport.transferId = transferId;
            this.transport.frames = frames;
            this.transport.replies = replies;
            this.transport.spool = spoolDirectory();
        }

        private Path destination() {
            return spoolDirectory().resolve("pulled.bin");
        }

        private String log() {
            return String.join("\n", frames);
        }

        private boolean saw(String lineStart) {
            return frames.stream().anyMatch(f -> f.startsWith(lineStart));
        }

        private String first(String type) {
            return frames.stream()
                    .filter(f -> f.startsWith(type + " "))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("no " + type + " frame left this side\n" + log()));
        }

        private long countOf(String type) {
            return frames.stream().filter(f -> f.startsWith(type + " ")).count();
        }
    }

    /**
     * The handler is here only to answer {@code sessionFor}: one path, one session, no registry.
     */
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

    /**
     * Ledger answers limited to the two questions this path asks: whether somebody left a stop, and whether a
     * progress report found a row. A stop is only reported once {@code gate} exists, because a driver asked
     * to stop before it has received anything has nothing on disk to throw away — and a witness that samples
     * an absence it never could have seen would prove nothing.
     */
    private static final class StoppedRows implements TransferLedger {

        private final Map<String, String> cancels;
        private final Path gate;

        private StoppedRows(Map<String, String> cancels, Path gate) {
            this.cancels = cancels;
            this.gate = gate;
        }

        @Override
        public void opened(Transfer transfer) {
            // The use case opens rows; neither path here depends on one existing.
        }

        @Override
        public boolean finished(
                TenantId tenant,
                String transferId,
                State state,
                long bytesTransferred,
                Verified verified,
                String detail,
                Instant at) {
            return false;
        }

        @Override
        public Optional<Transfer> find(TenantId tenant, String transferId) {
            return Optional.empty();
        }

        @Override
        public Optional<Transfer> findById(String transferId) {
            return Optional.empty();
        }

        @Override
        public boolean requestCancel(TenantId tenant, String transferId, String reason, Instant at) {
            return false;
        }

        @Override
        public Optional<String> cancelRequested(TenantId tenant, String transferId) {
            String reason = cancels.get(transferId);
            return reason != null && Files.exists(gate) ? Optional.of(reason) : Optional.empty();
        }

        @Override
        public List<Transfer> recent(TenantId tenant, AgentId agent, int limit) {
            return List.of();
        }

        @Override
        public boolean progress(TenantId tenant, String transferId, long bytesTransferred, Instant at) {
            return false;
        }

        @Override
        public int collect(Instant now, Duration keep) {
            return 0;
        }
    }

    /**
     * A peer that answers a pull request with the scripted frames, and that writes down what the spool looked
     * like at the instant every frame left.
     */
    private final class RecordingTransport implements WebSocketSession {

        private volatile AgentSession session;
        private volatile String transferId;
        private volatile List<TransferFrame> replies = List.of();
        private volatile List<String> frames;
        private volatile Path spool;
        private volatile boolean open = true;

        @Override
        public void sendMessage(WebSocketMessage<?> message) throws IOException {
            MsgType type = CODEC.decode((String) message.getPayload()).type();
            String line = type + " " + sample();
            if (type == MsgType.FILE_PULL_REQUEST) {
                for (TransferFrame frame : replies) {
                    session.deliverTransfer(frame);
                }
            }
            frames.add(line);
        }

        /**
         * Read at the moment of the send: the three facts the peer is about to act on, as this side's own
         * disk reports them.
         */
        private String sample() {
            return "partial=" + Files.exists(spool.resolve(transferId + ".partial"))
                    + " sidecar=" + Files.exists(spool.resolve(transferId + ".meta"))
                    + " file=" + Files.exists(spool.resolve("pulled.bin"));
        }

        @Override
        public void close(CloseStatus status) {
            open = false;
        }

        @Override
        public void close() {
            close(CloseStatus.NORMAL);
        }

        @Override
        public boolean isOpen() {
            return open;
        }

        @Override
        public String getId() {
            return "pull-transport";
        }

        @Override
        public URI getUri() {
            return URI.create("ws://127.0.0.1/api/v1/agent/session");
        }

        @Override
        public HttpHeaders getHandshakeHeaders() {
            return new HttpHeaders();
        }

        @Override
        public Map<String, Object> getAttributes() {
            return Map.of();
        }

        @Override
        public Principal getPrincipal() {
            return null;
        }

        @Override
        public InetSocketAddress getLocalAddress() {
            return new InetSocketAddress("127.0.0.1", 0);
        }

        @Override
        public InetSocketAddress getRemoteAddress() {
            return new InetSocketAddress("127.0.0.1", 0);
        }

        @Override
        public String getAcceptedProtocol() {
            return null;
        }

        @Override
        public void setTextMessageSizeLimit(int messageSizeLimit) {
            // The decorator never asks; nothing here pretends to enforce it.
        }

        @Override
        public int getTextMessageSizeLimit() {
            return 0;
        }

        @Override
        public void setBinaryMessageSizeLimit(int messageSizeLimit) {
            // See setTextMessageSizeLimit.
        }

        @Override
        public int getBinaryMessageSizeLimit() {
            return 0;
        }

        @Override
        public List<WebSocketExtension> getExtensions() {
            return List.of();
        }
    }
}
