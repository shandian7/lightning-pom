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
import com.lightningpom.core.port.FilePullGateway;
import com.lightningpom.core.port.FileTransferRejectedException;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.FileAck;
import com.lightningpom.protocol.FileCancel;
import com.lightningpom.protocol.FileChunk;
import com.lightningpom.protocol.FileClose;
import com.lightningpom.protocol.FileFinished;
import com.lightningpom.protocol.FilePullAvailable;
import com.lightningpom.protocol.FilePullRequest;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.TransferFrame;
import com.lightningpom.session.transfer.FileRejectedException;
import com.lightningpom.session.transfer.PartialTransfer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Receives a pull on the control plane: the same verified spool the agent uses when it is the receiver,
 * turned around.
 *
 * <p>The order is the point. A block is digested and checked before it is written; every block is
 * acknowledged only as far as the file is contiguous, because an ack that promised a hole would make the
 * sender believe it could stop; and the file is published by rename only after its whole-file digest matches
 * what the agent declared. A pull that fails therefore leaves nothing at the destination — which is the
 * property the old code base lacked, where a merge asserted its checksum after writing the result and left
 * the corrupt file in place of a good one.
 */
public class WebSocketFilePullGateway implements FilePullGateway {

    private final AgentSessionHandler sessions;
    private final TransferSpool spool;
    private final CancelWatch cancels;
    private final ProgressWatch progress;
    private final int chunkBytes;
    private final Duration expiry;
    private final Duration replyTimeout;
    /**
     * The largest file this deployment will carry in one pull. It is the same number the upload half enforces
     * ({@code lightningpom.transfer.max-file-bytes}), because "how big a file may this platform hold" is one
     * policy and two answers would be a deployment that accepts an upload it refuses to download.
     */
    private final long maxFileBytes;

    public WebSocketFilePullGateway(
            AgentSessionHandler sessions,
            TransferSpool spool,
            CancelWatch cancels,
            ProgressWatch progress,
            int chunkBytes,
            Duration expiry,
            Duration replyTimeout,
            long maxFileBytes) {
        this.sessions = sessions;
        this.spool = spool;
        this.cancels = cancels;
        this.progress = progress;
        this.chunkBytes = chunkBytes;
        this.expiry = expiry;
        this.replyTimeout = replyTimeout;
        this.maxFileBytes = maxFileBytes;
    }

    // PMD.CloseResource: every exit path publishes the held partial (closing its channel) or discards it
    // through discard()/abort(); the local is cleared after publish so a later failure cannot abort it.
    @SuppressWarnings("PMD.CloseResource")
    @Override
    public Pulled pull(AgentRecord agent, FilePull pull) {
        AgentSession session = sessions.sessionFor(agent.id())
                .filter(AgentSession::isAuthenticated)
                .orElseThrow(() -> new AgentUnreachableException("agent " + agent.name() + " has no live session"));

        if (!session.supportsFiles()) {
            throw new FileTransferRejectedException(
                    ErrorCode.NOT_SUPPORTED, "agent " + agent.name() + " did not advertise the files capability");
        }

        // Whoever creates the leftovers is the one who takes them back: a pull is the only thing that writes
        // into this directory, and a download is the only moment anybody is about to be asked to trust it.
        spool.discardExpired(Instant.now(), expiry);

        String transferId = pull.transferId();
        FilePullRequest request = new FilePullRequest(
                transferId,
                pull.rootId(),
                pull.relativePath(),
                chunkBytes,
                Instant.now().plus(expiry));
        BlockingQueue<TransferFrame> frames = session.transfersFor(transferId);
        PartialTransfer held = null;
        FilePullAvailable available;

        try {
            session.send(MsgType.FILE_PULL_REQUEST, request);
            available = await(session, agent.tenant(), frames, FilePullAvailable.class, transferId);
            held = beginPull(agent, pull, transferId, available);
            receive(session, agent.tenant(), frames, held, available, transferId);
            held.publish();
            held = null;
            session.send(MsgType.FILE_FINISHED, FileFinished.succeeded(transferId));
        } catch (FileRejectedException | FileTransferRejectedException refusal) {
            discard(held);
            reportFailure(session, transferId, refusal);
            throw refusal instanceof FileTransferRejectedException typed
                    ? typed
                    : new FileTransferRejectedException(ErrorCode.INVALID_REQUEST, refusal.getMessage());
        } catch (IOException lost) {
            discard(held);
            throw new AgentUnreachableException(
                    "agent " + agent.name() + " lost the session during pull " + transferId, lost);
        } catch (InterruptedException stalled) {
            discard(held);
            Thread.currentThread().interrupt();
            throw new AgentUnreachableException("interrupted during pull " + transferId, stalled);
        } catch (UncheckedIOException | IllegalStateException gone) {
            // A closed transport reports itself by throwing, and "the peer is gone" must not reach the
            // caller as an unmapped 500 the way it would have before this clause.
            discard(held);
            throw new AgentUnreachableException("agent " + agent.name() + " closed during pull " + transferId, gone);
        } finally {
            spool.finishReceiving(transferId);
            session.finishTransfer(transferId);
            cancels.finished(transferId);
            progress.finished(transferId);
        }
        return new Pulled(pull.destination(), available.sizeBytes(), available.sha256());
    }

    /** Checks the declared size before touching the spool, then starts the guarded partial transfer. */
    private PartialTransfer beginPull(AgentRecord agent, FilePull pull, String transferId, FilePullAvailable available)
            throws IOException {
        if (available.sizeBytes() > maxFileBytes) {
            // Refused before the spool is touched: a partial of a file this deployment will never publish is
            // garbage the moment it is created, and the agent has already stated the size. TOO_LARGE is the
            // same code the push half answers its own ceiling with, so both directions say one thing.
            throw new FileTransferRejectedException(
                    ErrorCode.TOO_LARGE,
                    "agent " + agent.name() + " declared " + available.sizeBytes()
                            + " bytes; this deployment accepts at most " + maxFileBytes);
        }
        Files.createDirectories(spool.directory());
        // From the moment the partial exists until this pull ends, a concurrent pull's sweep must not
        // take it: its sidecar's deadline is not evidence that this driver is gone.
        spool.beginReceiving(transferId);
        return PartialTransfer.start(
                spool.directory(),
                transferId,
                pull.destination(),
                available.sizeBytes(),
                available.sha256().toHex(),
                available.chunkBytes(),
                Instant.now().plus(expiry),
                true);
    }

    /**
     * Take blocks until the agent closes the transfer, acking as far as the file is contiguous each time.
     */
    private void receive(
            AgentSession session,
            TenantId tenant,
            BlockingQueue<TransferFrame> frames,
            PartialTransfer held,
            FilePullAvailable available,
            String transferId)
            throws IOException, InterruptedException {
        while (true) {
            TransferFrame frame = await(session, tenant, frames, TransferFrame.class, transferId);
            if (frame instanceof FileChunk chunk) {
                handleChunk(session, tenant, held, transferId, chunk);
            } else if (frame instanceof FileClose closing) {
                handleClose(held, available, closing);
                return;
            } else {
                rejectTerminalFrame(frame);
            }
        }
    }

    private void handleChunk(
            AgentSession session, TenantId tenant, PartialTransfer held, String transferId, FileChunk chunk)
            throws IOException {
        byte[] block = chunk.data().bytes();
        if (!chunk.digestMatches(block)) {
            throw new FileTransferRejectedException(
                    ErrorCode.INVALID_REQUEST, "block " + chunk.index() + " does not match its own digest");
        }
        held.writeBlock(chunk.index(), block, chunk.sha256().toHex());
        session.send(MsgType.FILE_ACK, new FileAck(transferId, held.contiguousThrough(), held.bytesReceived()));
        // This side is the receiver, so it is this side's turn to say how far the bytes got. The
        // number is what was written, not what was sent: on a pull the row describes the file the
        // control plane is assembling, and that is the only one it can vouch for.
        progress.reported(tenant, transferId, held.bytesReceived(), Instant.now());
    }

    private static void handleClose(PartialTransfer held, FilePullAvailable available, FileClose closing) {
        if (!closing.sha256().equals(available.sha256())) {
            throw new FileTransferRejectedException(
                    ErrorCode.CONFLICT, "the close declared a different digest than the file was announced with");
        }
        if (!held.missingBlocks().isEmpty()) {
            throw new FileTransferRejectedException(
                    ErrorCode.CONFLICT,
                    held.missingBlocks().size() + " of " + available.blockCount() + " blocks never arrived");
        }
    }

    private static void rejectTerminalFrame(TransferFrame frame) {
        if (frame instanceof FileCancel cancelled) {
            // Either the peer gave up on its own half, or this instance cancelled the transfer and woke
            // its own driver through the queue. Both mean the same thing to whoever is blocked here.
            throw new FileTransferRejectedException(ErrorCode.CANCELLED, cancelled.reason());
        }
        if (frame instanceof FileFinished finished && !finished.succeeded()) {
            throw new FileTransferRejectedException(finished.code(), "agent refused the pull: " + finished.detail());
        }
    }

    /**
     * Wait for the next frame of the requested kind, failing the transfer rather than waiting forever: a
     * peer that has died mid-file is indistinguishable from a slow one until somebody sets a deadline.
     *
     * <p>Checked in ticks rather than one long park because a cancel recorded by a different instance — the
     * operator's request landed on a control plane that holds no socket — has no way to reach this thread
     * except through the ledger row it left behind. Somebody has to look.
     */
    private <T> T await(
            AgentSession session,
            TenantId tenant,
            BlockingQueue<TransferFrame> frames,
            Class<T> expected,
            String transferId)
            throws InterruptedException {
        long deadline = System.nanoTime() + replyTimeout.toNanos();
        while (true) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                throw new FileTransferRejectedException(
                        ErrorCode.TIMEOUT,
                        "no " + expected.getSimpleName() + " for transfer " + transferId + " within "
                                + replyTimeout.toMillis() + "ms");
            }
            Optional<String> asked = cancels.noticed(session, tenant, transferId);
            if (asked.isPresent()) {
                throw new FileTransferRejectedException(ErrorCode.CANCELLED, asked.get());
            }
            TransferFrame frame = frames.poll(
                    Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(CancelWatch.POLL_MILLIS)), TimeUnit.NANOSECONDS);
            if (frame == null) {
                continue;
            }
            rejectIfAborted(frame, transferId);
            if (expected.isInstance(frame)) {
                return expected.cast(frame);
            }
        }
    }

    private static void rejectIfAborted(TransferFrame frame, String transferId) {
        if (frame instanceof AgentSession.SessionGone) {
            // Reported as unreachable rather than as a timeout: the peer is not connected, and the
            // difference is the difference between "retry later" and "this machine is down".
            throw new AgentUnreachableException("the session ended during pull " + transferId);
        }
        if (frame instanceof FileCancel cancelled) {
            // Recognised here as well as in the receive loop, because the cancel can arrive before the
            // agent has finished announcing the file. Dropping it on the floor would leave the operator
            // with a 202 for a transfer that carries on to completion — the queue would then hold nothing
            // else the driver obeys.
            throw new FileTransferRejectedException(ErrorCode.CANCELLED, cancelled.reason());
        }
        if (frame instanceof FileFinished finished && !finished.succeeded()) {
            // A refusal arrives where an announcement or a block was expected. Swallowing it would turn
            // the agent's reason into a timeout, which is the difference between "the path is refused"
            // and "the machine is slow".
            throw new FileTransferRejectedException(finished.code(), finished.detail());
        }
    }

    private void reportFailure(AgentSession session, String transferId, Exception refusal) {
        // The terminal frame carries the same code the caller was given: a peer that hears "invalid request" for
        // a file its own announcement said was too large would have no reason to stop announcing it.
        ErrorCode code =
                refusal instanceof FileTransferRejectedException typed ? typed.code() : ErrorCode.INVALID_REQUEST;
        try {
            session.send(
                    MsgType.FILE_FINISHED, FileFinished.failed(transferId, code, String.valueOf(refusal.getMessage())));
        } catch (RuntimeException bestEffortFailure) {
            // swallow: the reason already reached the caller; the agent finds out by noticing the transfer never
            // finished, and its own expiry collects whatever it had written down.

            System.getLogger(WebSocketFilePullGateway.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    private static void discard(PartialTransfer held) {
        if (held == null) {
            return;
        }
        try {
            held.abort();
        } catch (IOException bestEffortFailure) {
            // The partial is left for the collector; failing inside a failure path would bury the reason.

            System.getLogger(WebSocketFilePullGateway.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }
}
