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

import com.lightningpom.protocol.Base64Bytes;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.FileAck;
import com.lightningpom.protocol.FileCancel;
import com.lightningpom.protocol.FileChunk;
import com.lightningpom.protocol.FileClose;
import com.lightningpom.protocol.FileFinished;
import com.lightningpom.protocol.FilePullAvailable;
import com.lightningpom.protocol.FilePullRequest;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.OpaqueBytes;
import com.lightningpom.protocol.TransferFrame;
import com.lightningpom.session.transfer.FileAbsentException;
import com.lightningpom.session.transfer.FileRejectedException;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * The agent's side of a pull: it reads one of its own files out in blocks, paced by the control plane's acks.
 *
 * <p>The sending loop runs on its own thread, not in the WebSocket listener. The JDK delivers the next frame
 * only after the listener calls {@code request(1)}, so a loop that sent blocks from inside the listener and
 * waited for an ack would be waiting for a frame it was preventing from arriving — a deadlock that looks
 * like a slow network. Commands already work this way; this follows them.
 *
 * <p>Nothing here decides what is a legal path. That question has exactly one answer in this codebase, in
 * {@link FileRoots}, and the pull direction asks it the same way the push direction does.
 */
public final class FilePullServing implements AutoCloseable {

    /** Open pulls one agent will serve at once, so a big file cannot occupy every thread on a small box. */
    static final int MAX_ACTIVE = 4;

    /** How long to wait for the next ack before giving up on this peer. */
    static final Duration ACK_TIMEOUT = Duration.ofSeconds(30);

    /** Unacknowledged blocks in flight, matching the budget the push direction sends with. */
    static final int MAX_IN_FLIGHT = 4;

    private final FileRoots roots;
    private final Map<String, Active> active = new ConcurrentHashMap<>();
    private final ExecutorService senders = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("agent-pull-", 0).factory());

    public FilePullServing(FileRoots roots) {
        this.roots = roots;
    }

    public boolean canServeFiles() {
        return roots.enabled();
    }

    public int activeTransfers() {
        return active.size();
    }

    /**
     * Handles one frame addressed to the pull server; anything else is left to whoever asked.
     */
    public void handle(MsgType type, Object body, TransferSink sink) {
        switch (type) {
            case FILE_PULL_REQUEST -> admit((FilePullRequest) body, sink);
            case FILE_ACK -> route((TransferFrame) body);
            case FILE_FINISHED -> close((FileFinished) body);
            case FILE_CANCEL -> cancel((FileCancel) body);
            default -> {
                // Not ours.
            }
        }
    }

    /**
     * Stops shipping a file the initiator no longer wants.
     *
     * <p>No answer is sent, which is the asymmetry with the push side: there, this agent holds the partial
     * that the sender is waiting to hear about, so a terminal frame is the reply. Here the control plane is
     * the one that asked, it is the one holding the half-received file, and its own driver is what it woke
     * up — a frame back at it would only re-tell it what it just decided.
     */
    private void cancel(FileCancel cancel) {
        Active transfer = active.remove(cancel.transferId());
        if (transfer != null) {
            transfer.cancel();
        }
    }

    /**
     * Every open pull loses its peer at once. Their sender threads are interrupted rather than left
     * spinning on acks that will never come.
     */
    public void sessionEnded() {
        for (Active transfer : new ArrayList<>(active.values())) {
            transfer.cancel();
        }
        active.clear();
    }

    @Override
    public void close() {
        sessionEnded();
        senders.shutdownNow();
    }

    // PMD.CloseResource: the opened source is owned by the Active transfer stored in the map and is closed
    // when that transfer ends; the method itself only hands it over.
    @SuppressWarnings("PMD.CloseResource")
    private void admit(FilePullRequest request, TransferSink sink) {
        if (!roots.enabled()) {
            refuse(
                    sink,
                    request.transferId(),
                    ErrorCode.NOT_SUPPORTED,
                    "this agent has no file roots configured, so file transfer is off");
            return;
        }
        if (active.size() >= MAX_ACTIVE) {
            refuse(
                    sink,
                    request.transferId(),
                    ErrorCode.RATE_LIMITED,
                    "this agent is already serving " + active.size() + " pulls");
            return;
        }

        Path file;
        try {
            file = roots.resolveForRead(request.rootId(), request.relativePath());
        } catch (FileRejectedException e) {
            refuse(sink, request.transferId(), refusalCode(e), e.getMessage());
            return;
        }

        try {
            PullSource source = PullSource.open(file, request.chunkBytes());
            FilePullAvailable available = new FilePullAvailable(
                    request.transferId(),
                    source.sizeBytes(),
                    OpaqueBytes.fromHex(source.fileSha256()),
                    source.chunkBytes());
            Active transfer = new Active(available.transferId(), source, available.blockCount(), sink);
            active.put(available.transferId(), transfer);
            sink.send(MsgType.FILE_PULL_AVAILABLE, available);
            transfer.start(senders.submit(() -> sendBlocks(transfer)));
        } catch (FileRejectedException e) {
            refuse(sink, request.transferId(), refusalCode(e), e.getMessage());
        } catch (IOException e) {
            refuse(
                    sink,
                    request.transferId(),
                    ErrorCode.INTERNAL,
                    "cannot read " + file.getFileName() + ": " + e.getMessage());
        }
    }

    /**
     * The code a refusal travels under. The absent answer is its own code because the control plane's
     * release-rollback capture reads it: "there was nothing there" means the release creates that file and
     * a rollback deletes it, while any other refusal means the old content could not be inspected and the
     * release must not overwrite it.
     */
    private static ErrorCode refusalCode(FileRejectedException refused) {
        return refused instanceof FileAbsentException ? ErrorCode.NO_SUCH_FILE : ErrorCode.INVALID_REQUEST;
    }

    private void sendBlocks(Active transfer) {
        try {
            for (int index = 0; index < transfer.blockCount; index++) {
                if (transfer.cancelled) {
                    return;
                }
                while (index - transfer.ackedThrough >= MAX_IN_FLIGHT) {
                    if (!transfer.awaitAck()) {
                        return;
                    }
                }
                byte[] block = transfer.source.readBlock(index);
                transfer.sink.send(
                        MsgType.FILE_CHUNK,
                        new FileChunk(transfer.transferId, index, FileChunk.digestOf(block), Base64Bytes.of(block)));
            }
            transfer.sink.send(
                    MsgType.FILE_CLOSE,
                    new FileClose(
                            transfer.transferId,
                            transfer.source.sizeBytes(),
                            OpaqueBytes.fromHex(transfer.source.fileSha256())));
        } catch (IOException | RuntimeException bestEffortFailure) {
            // The peer is gone or the disk failed. It will notice the transfer never finished; there is
            // nothing left to say on a session that cannot carry it.

            System.getLogger(FilePullServing.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        } finally {
            active.remove(transfer.transferId);
            transfer.closeSource();
        }
    }

    private void route(TransferFrame frame) {
        if (frame instanceof FileAck ack) {
            Active transfer = active.get(ack.transferId());
            if (transfer != null) {
                transfer.offer(ack);
            }
        }
    }

    private void close(FileFinished finished) {
        Active transfer = active.remove(finished.transferId());
        if (transfer != null) {
            transfer.cancel();
        }
    }

    private void refuse(TransferSink sink, String transferId, ErrorCode code, String reason) {
        sink.send(MsgType.FILE_FINISHED, FileFinished.failed(transferId, code, reason));
    }

    /**
     * One pull in flight: where the reader is, how far the peer has acknowledged, and the queue the
     * listener feeds.
     */
    private static final class Active {

        private final String transferId;
        private final PullSource source;
        private final int blockCount;
        private final TransferSink sink;
        private final BlockingQueue<FileAck> acks = new ArrayBlockingQueue<>(MAX_ACTIVE * 8);
        private volatile int ackedThrough = -1;
        private volatile boolean cancelled;
        private volatile Future<?> sender;

        Active(String transferId, PullSource source, int blockCount, TransferSink sink) {
            this.transferId = transferId;
            this.source = source;
            this.blockCount = blockCount;
            this.sink = sink;
        }

        /**
         * Hands over the task that is shipping this file, so a cancel can reach a thread parked on an ack.
         * Cancelling before this lands is not lost: the sender has not started, and {@code cancel} on a queued
         * task drops it.
         */
        void start(Future<?> task) {
            sender = task;
            if (cancelled) {
                task.cancel(true);
            }
        }

        void offer(FileAck ack) {
            if (!acks.offer(ack)) {
                // The queue holds eight times the in-flight budget; only a peer flooding acks can fill it,
                // and dropping the extra keeps the reader thread from blocking on a transfer already stalled.
                return;
            }
        }

        /**
         * @return false when the peer went quiet or the session ended, which ends this pull.
         */
        boolean awaitAck() {
            try {
                FileAck ack = acks.poll(ACK_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
                if (ack == null) {
                    return false;
                }
                ackedThrough = Math.max(ackedThrough, ack.throughIndex());
                return true;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }

        void cancel() {
            cancelled = true;
            closeSource();
            Future<?> task = sender;
            if (task != null) {
                // The interrupt is what makes this immediate. A sender parked in awaitAck would otherwise sit
                // out the whole reply deadline holding a file handle for a peer that has already said stop.
                task.cancel(true);
            }
        }

        void closeSource() {
            try {
                source.close();
            } catch (IOException bestEffortFailure) {
                // Nothing to report to; the file handle is going away either way.

                System.getLogger(FilePullServing.class.getName())
                        .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
            }
        }
    }
}
