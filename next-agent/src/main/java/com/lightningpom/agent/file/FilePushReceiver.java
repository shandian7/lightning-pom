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
package com.lightningpom.agent.file;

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
import com.lightningpom.session.transfer.FileRejectedException;
import com.lightningpom.session.transfer.PartialTransfer;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

/**
 * The agent's side of a push: {@code FILE_OPEN / FILE_CHUNK / FILE_CLOSE} become a file on disk, and every
 * answer the control plane is owed gets sent.
 *
 * <p>Three rules hold here. Anything decidable is decided at the open — size, root, path and expiry are
 * refused before a byte arrives, so a rejection is cheap and a partial file is never a result. A block is
 * written only after its digest is checked against its own bytes, so a wrong-index block cannot become part
 * of the file. And every failure is terminal and answered, so a peer never guesses whether this side waits.
 *
 * <p>Replies leave through the {@link TransferSink} the caller supplies rather than a session object: what a
 * reply <em>is</em> belongs to the protocol, how it is <em>sent</em> to the session, so this machine tests offline.
 *
 * <p>Three threads reach this object, and the two maps below are the only state they share: the WebSocket
 * listener delivers frames and ends the session, the {@code lightningpom-heartbeat} thread reads the published
 * ids for the next beat, and the daemon's connect path sweeps expired transfers before it dials. Every touch
 * of {@code active} and {@code completed} happens under {@code stateLock}, and no file operation happens
 * under it — a sweep holding the lock across {@code PartialTransfer.collect} would stall the beat for a walk.
 */
public final class FilePushReceiver {

    /**
     * How many transfers one agent holds open at once. Bounded because each one is a file handle, a partial on
     * disk, and an entry in a map that would otherwise only ever grow.
     */
    static final int MAX_ACTIVE = 4;

    /**
     * How many published-but-unreconciled transfers one agent remembers for the heartbeat to report. Bounded
     * so a machine that completes faster than the platform reconciles cannot grow the heartbeat without limit;
     * the eldest fall out and the platform's own collector ages the row out. The expiry sweep is the primary
     * bound, this is the width guard.
     */
    static final int MAX_COMPLETED = 256;

    private final FileRoots roots;
    private final Path workspace;
    private final Map<String, ActivePush> active = new LinkedHashMap<>();
    /**
     * Transfers this agent has published, keyed by id and valued by its own expiry. Reported in the heartbeat
     * so the control plane can close a row whose driver died after the bytes landed; survives session end,
     * because the file is on disk and the fact does not end with the session.
     */
    private final Map<String, Instant> completed = new LinkedHashMap<>();

    /** Guards both maps only. Insertion order is kept because the eldest published id is the one evicted. */
    private final ReentrantLock stateLock = new ReentrantLock();

    public FilePushReceiver(FileRoots roots, Path workspace) {
        this.roots = roots;
        this.workspace = workspace;
    }

    /**
     * A receiver that will refuse everything, for an agent that never configured roots — and for tests of
     * the session that have no business writing files. With no roots the refusal happens in the open before
     * the workspace is touched, so the path below is provably never used.
     */
    public static FilePushReceiver disabled() {
        return new FilePushReceiver(FileRoots.disabled(), Path.of(System.getProperty("java.io.tmpdir")));
    }

    /**
     * False when this agent has no configured roots. Then {@code files} is not advertised, and the control
     * plane refuses a transfer before sending any byte rather than watching one fail.
     */
    public boolean canAcceptFiles() {
        return roots.enabled();
    }

    public int activeTransfers() {
        stateLock.lock();
        try {
            return active.size();
        } finally {
            stateLock.unlock();
        }
    }

    /**
     * The published transfers this agent still remembers, for the heartbeat to report. Sorted so two beats
     * carrying the same set read identically; remembering them until expiry lets a lost beat be retried.
     */
    public List<String> completedTransferIds() {
        stateLock.lock();
        try {
            return completed.keySet().stream().sorted().toList();
        } finally {
            stateLock.unlock();
        }
    }

    private void rememberCompleted(String transferId, Instant expiresAt) {
        stateLock.lock();
        try {
            completed.put(transferId, expiresAt);
            while (completed.size() > MAX_COMPLETED) {
                completed.remove(completed.keySet().iterator().next());
            }
        } finally {
            stateLock.unlock();
        }
    }

    /** Handles one push frame. Anything else is ignored: guessing at a state machine from another frame is worse
     * than saying nothing. */
    public void handle(MsgType type, Object body, TransferSink sink) {
        switch (type) {
            case FILE_OPEN -> open((FileOpen) body, sink);
            case FILE_CHUNK -> chunk((FileChunk) body, sink);
            case FILE_CLOSE -> finish((FileClose) body, sink);
            case FILE_CANCEL -> cancel((FileCancel) body, sink);
            default -> {
                // Not ours.
            }
        }
    }

    /**
     * Gives up on a transfer and, unlike a dropped link, <em>deletes</em> what was received: a link that dies
     * leaves the partial for a later resume, while a cancel says no later session is coming.
     *
     * <p>A terminal frame comes back even when nothing is open under that id: the sender asked this side to
     * stop and forget, and "there was nothing here" is an answer worth hearing.
     */
    private void cancel(FileCancel cancel, TransferSink sink) {
        ActivePush transfer = takeActive(cancel.transferId());
        discard(transfer);
        refuse(
                sink,
                cancel.transferId(),
                ErrorCode.CANCELLED,
                transfer == null ? "nothing open here under " + cancel.transferId() : cancel.reason());
    }

    /**
     * Called when the session ends. Handles are closed so nothing waits on a peer that has gone; the partial
     * and its sidecar stay, because that is what a resume reads, until they expire and {@link #sweep}
     * collects them.
     */
    public void sessionEnded() {
        List<ActivePush> open;
        stateLock.lock();
        try {
            open = new ArrayList<>(active.values());
            active.clear();
        } finally {
            stateLock.unlock();
        }
        for (ActivePush transfer : open) {
            ActivePush.closeQuietly(transfer);
        }
    }

    /**
     * Collects expired transfers that are not currently open here.
     */
    public int sweep(Instant now) {
        Set<String> openIds;
        stateLock.lock();
        try {
            completed.entrySet().removeIf(entry -> entry.getValue().isBefore(now));
            openIds = new HashSet<>(active.keySet());
        } finally {
            stateLock.unlock();
        }
        return PartialTransfer.collect(workspace, now, openIds);
    }

    // PMD.CloseResource: the opened partial is immediately handed to the active map, whose ActivePush owns
    // it until finish/cancel/session close.
    @SuppressWarnings("PMD.CloseResource")
    private void open(FileOpen open, TransferSink sink) {
        if (open.direction() != FileDirection.PUSH) {
            refuse(
                    sink,
                    open.transferId(),
                    ErrorCode.NOT_SUPPORTED,
                    "this agent serves PUSH only; " + open.direction() + " content is not sent from here yet");
            return;
        }
        if (open.expiresAt().isBefore(Instant.now())) {
            refuse(sink, open.transferId(), ErrorCode.INVALID_REQUEST, "the transfer had already expired");
            return;
        }
        boolean alreadyOpen;
        int openCount;
        stateLock.lock();
        try {
            alreadyOpen = active.containsKey(open.transferId());
            openCount = active.size();
        } finally {
            stateLock.unlock();
        }
        if (!alreadyOpen && openCount >= MAX_ACTIVE) {
            refuse(
                    sink,
                    open.transferId(),
                    ErrorCode.RATE_LIMITED,
                    "this agent already holds " + openCount + " transfers open");
            return;
        }
        Optional<String> overBudget = open.acknowledgementTooWide();
        if (overBudget.isPresent()) {
            // Checked before a partial is created, because the answer this open demands cannot be sent at
            // all: an acknowledgement naming every block is wider than one frame, the container drops the
            // session over it, and "the agent did not answer" is what a file that was never going to fit
            // looks like from the other end. Refusing says the numbers that are actually wrong.
            refuse(sink, open.transferId(), ErrorCode.TOO_LARGE, overBudget.get());
            return;
        }

        Path target;
        try {
            target = roots.resolveForWrite(open.rootId(), open.relativePath(), open.sizeBytes());
        } catch (FileRejectedException e) {
            refuse(sink, open.transferId(), ErrorCode.INVALID_REQUEST, e.getMessage());
            return;
        }

        try {
            PartialTransfer transfer = PartialTransfer.open(
                    workspace,
                    open.transferId(),
                    target,
                    open.sizeBytes(),
                    open.sha256().toHex(),
                    open.chunkBytes(),
                    open.expiresAt(),
                    open.replaceExisting());
            ActivePush.closeQuietly(takeActive(open.transferId()));
            stateLock.lock();
            try {
                active.put(open.transferId(), new ActivePush(transfer, open));
            } finally {
                stateLock.unlock();
            }
            sink.send(MsgType.FILE_OPEN_ACK, new FileOpenAck(open.transferId(), transfer.missingBlocks()));
        } catch (FileRejectedException | IOException e) {
            refuse(sink, open.transferId(), ErrorCode.INVALID_REQUEST, e.getMessage());
        }
    }

    private void chunk(FileChunk chunk, TransferSink sink) {
        ActivePush transfer = findActive(chunk.transferId());
        if (transfer == null) {
            refuse(
                    sink,
                    chunk.transferId(),
                    ErrorCode.NOT_FOUND,
                    "no transfer " + chunk.transferId() + " is open here");
            return;
        }

        try {
            byte[] block = chunk.data().bytes();
            if (!chunk.digestMatches(block)) {
                throw new FileRejectedException(
                        "block " + chunk.index() + " is not the bytes its digest" + " claims; nothing was written");
            }
            transfer.partial().writeBlock(chunk.index(), block, chunk.sha256().toHex());
            sink.send(
                    MsgType.FILE_ACK,
                    new FileAck(
                            chunk.transferId(),
                            transfer.partial().contiguousThrough(),
                            transfer.partial().bytesReceived()));
        } catch (FileRejectedException | IOException failure) {
            // Terminal on purpose. A block that cannot be written means this file will never match the
            // digest that was agreed, and deleting what is here says so more clearly than holding the door
            // open for a resend of something else.
            discard(transfer);
            refuse(sink, chunk.transferId(), ErrorCode.INVALID_REQUEST, failure.getMessage());
        }
    }

    private void finish(FileClose closing, TransferSink sink) {
        ActivePush transfer = findActive(closing.transferId());
        if (transfer == null) {
            refuse(
                    sink,
                    closing.transferId(),
                    ErrorCode.NOT_FOUND,
                    "no transfer " + closing.transferId() + " is open here");
            return;
        }

        if (!closing.sha256().equals(transfer.open().sha256())) {
            discard(transfer);
            refuse(
                    sink,
                    closing.transferId(),
                    ErrorCode.CONFLICT,
                    "the close declared " + closing.sha256().length() + " bytes of digest that the open"
                            + " did not agree to");
            return;
        }

        List<Integer> missing = transfer.partial().missingBlocks();
        if (!missing.isEmpty()) {
            // The partial survives: a peer still sending is not a wrong file; its bytes make the next open a resume.
            ActivePush.closeQuietly(transfer);
            takeActive(closing.transferId());
            sink.send(
                    MsgType.FILE_FINISHED,
                    FileFinished.failed(
                            closing.transferId(),
                            ErrorCode.CONFLICT,
                            missing.size() + " of " + transfer.partial().blockCount() + " blocks are still missing"));
            return;
        }

        try {
            transfer.partial().publish();
            takeActive(closing.transferId());
            rememberCompleted(closing.transferId(), transfer.open().expiresAt());
            sink.send(MsgType.FILE_FINISHED, FileFinished.succeeded(closing.transferId()));
        } catch (FileRejectedException | IOException failure) {
            // publish() deletes the partial on a digest mismatch; anything left is discarded so a retry
            // starts clean.
            discard(transfer);
            refuse(sink, closing.transferId(), ErrorCode.INVALID_REQUEST, failure.getMessage());
        }
    }

    private void refuse(TransferSink sink, String transferId, ErrorCode code, String reason) {
        sink.send(MsgType.FILE_FINISHED, FileFinished.failed(transferId, code, reason == null ? code.name() : reason));
    }

    private ActivePush findActive(String transferId) {
        stateLock.lock();
        try {
            return active.get(transferId);
        } finally {
            stateLock.unlock();
        }
    }

    private ActivePush takeActive(String transferId) {
        stateLock.lock();
        try {
            return active.remove(transferId);
        } finally {
            stateLock.unlock();
        }
    }

    private void discard(ActivePush transfer) {
        if (transfer == null) {
            return;
        }
        takeActive(transfer.open().transferId());
        try {
            transfer.partial().abort();
        } catch (IOException bestEffortFailure) {
            // The partial outlives its transfer only until the sweep runs; failing inside a failure handler
            // would only bury the reason that mattered.

            System.getLogger(FilePushReceiver.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }
}
