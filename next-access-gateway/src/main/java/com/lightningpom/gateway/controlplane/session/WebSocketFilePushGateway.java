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

import com.lightningpom.controlplane.session.ProgressWatch;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.agent.AgentRecord;
import com.lightningpom.core.port.AgentUnreachableException;
import com.lightningpom.core.port.FilePushGateway;
import com.lightningpom.core.port.FilePushGateway.FilePush;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.protocol.Base64Bytes;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.FileAck;
import com.lightningpom.protocol.FileCancel;
import com.lightningpom.protocol.FileChunk;
import com.lightningpom.protocol.FileClose;
import com.lightningpom.protocol.FileDirection;
import com.lightningpom.protocol.FileFinished;
import com.lightningpom.protocol.FileOpen;
import com.lightningpom.protocol.FileOpenAck;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.OpaqueBytes;
import com.lightningpom.protocol.TransferFrame;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Drives one push over the session the agent already holds open.
 *
 * <p>Pacing is the whole problem. The control plane's send buffer is finite, the agent allows only one
 * outstanding write per session, and the frame cap counts characters — so a sender that just loops over a
 * file either fills the buffer and loses the session, or outruns the receiver and gets an ack that arrives
 * after the bytes it describes were long sent. This sends at most {@link #MAX_IN_FLIGHT} chunks without an
 * ack and waits for the ack to advance before sending more, which is the only way to stay inside both.
 *
 * <p>Reads use {@code readNBytes}: it fills the buffer or reaches the end, so a short read from the disk
 * cannot silently become a short block on the wire. That exact mistake — one {@code read()} call, whatever
 * came back shipped as a chunk — is in the old codebase's upload path.
 */
public class WebSocketFilePushGateway implements FilePushGateway {

    /**
     * Sized to the control plane's send budget: four unacknowledged chunks plus the one in flight fits the
     * queue the session decorator is allowed to hold.
     */
    private static final int MAX_IN_FLIGHT = 4;

    /**
     * The sender's block size, taken from configuration. The receiver does not negotiate it — its
     * acknowledgement names no second number for the same fact — so the geometry is decided here, once, and
     * what this class owes the configuration is that the geometry it picks is one the receiver can answer:
     * see {@link #push}.
     */
    private final int chunkBytes;

    /** How long the agent may keep a partial after this transfer gives up. */
    private final Duration expiry;

    /**
     * How long to wait for one reply. A transfer as a whole may run for minutes; this is per step, so a peer
     * that stops answering is noticed in seconds rather than at the expiry.
     */
    private static final long REPLY_TIMEOUT_MILLIS = 30_000;

    private final AgentSessionHandler sessions;
    private final CancelWatch cancels;
    private final ProgressWatch progress;

    public WebSocketFilePushGateway(
            AgentSessionHandler sessions,
            CancelWatch cancels,
            ProgressWatch progress,
            int chunkBytes,
            Duration expiry) {
        this.sessions = sessions;
        this.cancels = cancels;
        this.progress = progress;
        this.chunkBytes = chunkBytes;
        this.expiry = expiry;
    }

    @Override
    public Pushed push(AgentRecord agent, FilePush push) {
        AgentSession session = sessions.sessionFor(agent.id())
                .filter(AgentSession::isAuthenticated)
                .orElseThrow(() -> new AgentUnreachableException("agent " + agent.name() + " has no live session"));

        if (!session.supportsFiles()) {
            // Refusing here costs nothing. Waiting for the agent to refuse costs the bytes of the whole file
            // and leaves a partial behind for its collector to find.
            throw new FileTransferRejectedException(
                    ErrorCode.NOT_SUPPORTED, "agent " + agent.name() + " did not advertise the files capability");
        }

        Path source = push.source();
        verifyDeclared(push);
        OpaqueBytes digest = push.sha256();
        FileOpen open = new FileOpen(
                push.transferId(),
                FileDirection.PUSH,
                push.rootId(),
                push.relativePath(),
                push.sizeBytes(),
                digest,
                chunkBytes,
                push.replaceExisting(),
                Instant.now().plus(expiry));

        open.acknowledgementTooWide().ifPresent(reason -> {
            // This side chose the block size, so this side is the one that can still say no cheaply. The
            // agent would refuse it too, but only after this thread had a session to talk through and the
            // file had been read once; and an open that got an answer too wide for a frame would have lost
            // the session over it, which is the failure this whole check exists to make unreadable no more.
            // The key is named because the person who can act on it is the one who set it here, not the one
            // operating the agent on the other end of the socket.
            throw new FileTransferRejectedException(
                    ErrorCode.TOO_LARGE,
                    reason + " (lightningpom.transfer.chunk-bytes is what this deployment pushes with)");
        });

        BlockingQueue<TransferFrame> replies = session.transfersFor(open.transferId());
        try {
            session.send(MsgType.FILE_OPEN, open);
            FileOpenAck holes = await(session, agent.tenant(), replies, FileOpenAck.class, open.transferId());
            sendBlocks(session, agent.tenant(), replies, open, source, push.sizeBytes(), holes.missingBlocks());

            session.send(MsgType.FILE_CLOSE, new FileClose(open.transferId(), push.sizeBytes(), digest));
            FileFinished finished = await(session, agent.tenant(), replies, FileFinished.class, open.transferId());
            if (!finished.succeeded()) {
                throw new FileTransferRejectedException(
                        finished.code(), "agent " + agent.name() + " refused the file: " + finished.detail());
            }
        } catch (IOException e) {
            throw new AgentUnreachableException("agent " + agent.name() + " lost the session mid-transfer", e);
        } catch (UncheckedIOException | IllegalStateException gone) {
            // The transport is closed, which the session reports by throwing rather than by returning false.
            // Same translation the command gateway makes: this is a machine that is not connected, not a
            // caller whose request the agent refused.
            throw new AgentUnreachableException(
                    "agent " + agent.name() + " closed during transfer " + open.transferId(), gone);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AgentUnreachableException(
                    "interrupted while pushing " + push.relativePath() + " to agent " + agent.name(), e);
        } finally {
            session.finishTransfer(open.transferId());
            cancels.finished(open.transferId());
            progress.finished(open.transferId());
        }
        return new Pushed(open.transferId(), push.sizeBytes(), digest);
    }

    /**
     * The file still has to be what the caller said it is. Only the size is checked here, because that is
     * the part a stale declaration shows up in immediately and cheaply: re-hashing the whole file to confirm
     * a digest would put back the second pass this design removed, and a declaration that lies about content
     * is caught anyway — by the receiver, against the whole-file digest, before anything is published.
     */
    private static void verifyDeclared(FilePush push) {
        long actual;
        try {
            actual = Files.size(push.source());
        } catch (IOException unreadable) {
            throw new IllegalStateException("cannot read the file being pushed: " + push.source(), unreadable);
        }
        if (actual != push.sizeBytes()) {
            throw new FileTransferRejectedException(
                    ErrorCode.CONFLICT,
                    "the file to push is " + actual + " bytes but the transfer declares " + push.sizeBytes());
        }
    }

    /**
     * Send the blocks the agent says it still needs, and only those: a resumed transfer re-reads the whole
     * file otherwise, which is the part of "resume" that is supposed to be cheap.
     *
     * <p>Reads are positional rather than sequential because the missing list is sparse, and each read is
     * looped until the buffer is full. The old upload path called {@code read()} once per chunk and shipped
     * whatever came back, which is how a short read became a silently truncated block.
     */
    private void sendBlocks(
            AgentSession session,
            TenantId tenant,
            BlockingQueue<TransferFrame> replies,
            FileOpen open,
            Path source,
            long size,
            List<Integer> missingBlocks)
            throws IOException, InterruptedException {
        int chunkBytes = open.chunkBytes();
        int blockCount = open.blockCount();

        // The holes list is a statement about the peer's disk: it holds everything before the first hole.
        // So the window opens there, not at -1 — seeding at -1 makes a resumed transfer wait for an ack
        // before it has sent a single block, and the peer has nothing to acknowledge. That is a deadlock,
        // and it only appears once something actually resumes, which is why nothing caught it earlier.
        int firstHole = missingBlocks.isEmpty() ? 0 : missingBlocks.getFirst();
        int lastSent = missingBlocks.isEmpty() ? blockCount - 1 : missingBlocks.getLast();
        int ackedThrough = firstHole - 1;

        try (FileChannel channel = FileChannel.open(source, StandardOpenOption.READ)) {
            for (int index : missingBlocks) {
                while (index - ackedThrough >= MAX_IN_FLIGHT) {
                    ackedThrough = Math.max(
                            ackedThrough,
                            await(session, tenant, replies, FileAck.class, open.transferId())
                                    .throughIndex());
                    reportProgress(tenant, open, size, ackedThrough);
                }
                byte[] block = readAt(channel, index, chunkBytes, size, source);
                session.send(
                        MsgType.FILE_CHUNK,
                        new FileChunk(open.transferId(), index, FileChunk.digestOf(block), Base64Bytes.of(block)));
            }
        }

        // The close is only honest once every block this sender actually shipped has been acknowledged.
        // Waiting for the whole file instead would hang on a hole list that is not a contiguous tail — which
        // the protocol cannot produce (blocks arrive in the order they are sent), and the agent's own close
        // check reports as a refusal naming the missing blocks rather than being second-guessed here.
        while (ackedThrough < lastSent) {
            ackedThrough = Math.max(
                    ackedThrough,
                    await(session, tenant, replies, FileAck.class, open.transferId())
                            .throughIndex());
            reportProgress(tenant, open, size, ackedThrough);
        }
    }

    /**
     * What the peer has acknowledged, as bytes. Contiguous because the acknowledgement says "through", and
     * capped by the declared size because the last block is short and the row must not claim a file longer
     * than the transfer declared.
     */
    private void reportProgress(TenantId tenant, FileOpen open, long size, int ackedThrough) {
        if (ackedThrough < 0) {
            return;
        }
        progress.reported(
                tenant,
                open.transferId(),
                Math.min(size, (long) (ackedThrough + 1) * open.chunkBytes()),
                Instant.now());
    }

    private static byte[] readAt(FileChannel channel, int index, int chunkBytes, long size, Path source)
            throws IOException {
        long offset = (long) index * chunkBytes;
        if (offset >= size) {
            throw new IOException("block " + index + " of " + source.getFileName() + " is past its end");
        }
        ByteBuffer buffer = ByteBuffer.allocate((int) Math.min(chunkBytes, size - offset));
        while (buffer.hasRemaining()) {
            if (channel.read(buffer, offset + buffer.position()) < 0) {
                throw new IOException("source " + source.getFileName() + " ended inside block " + index);
            }
        }
        return buffer.array();
    }

    /**
     * Wait for one reply of the requested kind. A failed terminal frame arriving early is raised rather than
     * swallowed, because "the agent gave up" has to reach the caller with the agent's own reason attached.
     *
     * <p>The wait is in ticks rather than one long park because this thread may be the only party that can act
     * on a cancel recorded by a different instance: the operator's request landed on a sibling with no socket,
     * so the instruction sits on the ledger row until somebody looks. Parking for the whole reply deadline
     * would make that somebody wait thirty seconds to notice a decision already made.
     */
    private <T> T await(
            AgentSession session,
            TenantId tenant,
            BlockingQueue<TransferFrame> replies,
            Class<T> expected,
            String transferId)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(REPLY_TIMEOUT_MILLIS);
        while (true) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw new InterruptedException("no " + expected.getSimpleName() + " for transfer " + transferId
                        + " within " + REPLY_TIMEOUT_MILLIS + "ms");
            }
            // Asked at the start of every step as well as when a tick runs out, and rate-limited inside the
            // watch: a peer that answers promptly would otherwise let a driver run a thousand blocks without
            // once looking at an instruction that was already there when it began.
            Optional<String> asked = cancels.noticed(session, tenant, transferId);
            if (asked.isPresent()) {
                throw new FileTransferRejectedException(ErrorCode.CANCELLED, asked.get());
            }
            TransferFrame reply = replies.poll(
                    Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(CancelWatch.POLL_MILLIS)), TimeUnit.NANOSECONDS);
            if (reply == null) {
                continue;
            }
            Optional<T> matched = classify(reply, expected, transferId);
            if (matched.isPresent()) {
                return matched.get();
            }
        }
    }

    /** Raises every terminal frame that must reach the caller, and answers the one reply kind being awaited. */
    private <T> Optional<T> classify(TransferFrame reply, Class<T> expected, String transferId) {
        if (reply instanceof AgentSession.SessionGone) {
            // The session ended. Reporting this as a timeout would tell the operator that a machine
            // which is not connected is merely slow, and would cost the whole reply deadline to say it.
            throw new AgentUnreachableException("the session ended during transfer " + transferId);
        }
        if (reply instanceof FileCancel cancelled) {
            // Either the peer gave up on its own half, or this instance cancelled the transfer and woke
            // its own driver through the queue. Both mean the same thing to whoever is blocked here.
            throw new FileTransferRejectedException(ErrorCode.CANCELLED, cancelled.reason());
        }
        if (reply instanceof FileFinished finished && !finished.succeeded()) {
            throw new FileTransferRejectedException(finished.code(), finished.detail());
        }
        return expected.isInstance(reply) ? Optional.of(expected.cast(reply)) : Optional.empty();
    }
}
