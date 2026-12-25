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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import com.lightningpom.session.transfer.PartialTransfer;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The agent's push state machine, driven frame by frame with no network in sight: the replies it owes and
 * the bytes it leaves on disk are what the contract is, so both are asserted here before anything is asked
 * of a real session.
 */
class FilePushReceiverTest {

    /** Five blocks at the receiver's smallest legal geometry: the shape every count below is written against. */
    private static final int CHUNK = 4096;

    private static final byte[] FILE = pattern(5 * CHUNK);
    private static final OpaqueBytes FILE_DIGEST = FileChunk.digestOf(FILE);

    @TempDir
    Path dir;

    private Path root;
    private Path workspace;
    private FilePushReceiver receiver;
    private final List<Recorded> replies = new ArrayList<>();

    @BeforeEach
    void exposeOneRoot() throws IOException {
        root = Files.createDirectories(dir.resolve("exposed"));
        // The agent will not create a directory for a transfer, so the operator's tree has to be there
        // first — this is the shape a real exposed root has.
        Files.createDirectories(root.resolve("apps"));
        workspace = PartialTransfer.workspaceUnder(dir.resolve("agent-data"));
        receiver = new FilePushReceiver(FileRoots.parse("apps=" + root, FileRoots.DEFAULT_MAX_FILE_BYTES), workspace);
        replies.clear();
    }

    @Test
    void aWholeTransferLandsTheFileAndAnswersEveryFrame() throws IOException {
        String id = id();
        open(id, "apps/deploy.jar", FILE.length);
        assertEquals(5, last(FileOpenAck.class).missingBlocks().size(), "a new transfer needs every block");

        for (int index = 0; index < 5; index++) {
            chunk(id, index, FILE);
        }
        assertEquals(4, last(FileAck.class).throughIndex(), "the last ack covers the whole file");
        assertEquals(FILE.length, last(FileAck.class).bytesReceived());

        close(id);
        FileFinished finished = last(FileFinished.class);
        assertTrue(finished.succeeded(), finished.detail());
        assertArrayEquals(FILE, Files.readAllBytes(root.resolve("apps/deploy.jar")));
        assertEquals(0, receiver.activeTransfers(), "a finished transfer stops being held open");
    }

    @Test
    void nothingIsWrittenToTheTargetUntilTheWholeFileIsVerified() throws IOException {
        String id = id();
        open(id, "apps/deploy.jar", FILE.length);
        chunk(id, 0, FILE);
        chunk(id, 1, FILE);

        close(id);
        FileFinished premature = last(FileFinished.class);
        assertFalse(premature.succeeded());
        assertEquals(ErrorCode.CONFLICT, premature.code());
        assertTrue(premature.detail().contains("missing"), premature.detail());
        assertFalse(
                Files.exists(root.resolve("apps/deploy.jar")),
                "a transfer that did not finish must not appear in the managed tree at all");

        // The bytes that did arrive are kept, so the next open of the same id continues rather than restarts.
        List<Integer> kept = resume(id, "apps/deploy.jar", FILE.length);
        assertEquals(List.of(2, 3, 4), kept, "only the blocks never sent are still missing");
    }

    /**
     * What a per-block digest is for: bytes that were altered in flight, or a block that arrived claiming an
     * index it does not belong to. The claim travels with the block, so a mismatch here is refused before
     * anything is written — the old protocol discovered the equivalent problem only at the end of a merge,
     * as a failed whole.
     */
    @Test
    void aBlockThatDisagreesWithItsOwnDigestEndsTheTransferAndWritesNothing() throws IOException {
        String id = id();
        open(id, "apps/deploy.jar", FILE.length);
        chunk(id, 0, FILE);

        byte[] tampered = Arrays.copyOf(slice(1, FILE), CHUNK);
        tampered[0] ^= 0x01;
        replies.clear();
        receiver.handle(
                MsgType.FILE_CHUNK,
                new FileChunk(id, 1, FileChunk.digestOf(slice(1, FILE)), Base64Bytes.of(tampered)),
                recorder());

        FileFinished failure = last(FileFinished.class);
        assertFalse(failure.succeeded());
        assertTrue(failure.detail().contains("digest"), failure.detail());
        assertFalse(
                Files.exists(workspace.resolve(id + ".partial")),
                "a poisoned block is a reason to discard the whole attempt, not to keep waiting");
        assertFalse(Files.exists(root.resolve("apps/deploy.jar")));
    }

    /**
     * The ordering every cancel-path test on the other side quietly depends on, pinned where it is produced.
     *
     * <p>A session or control-plane test can only read the filesystem after the terminal frame reaches it, so
     * its absence assertions are sound for one reason only: this handler discards before it answers, and a
     * delete completed before a frame is sent has happened on disk by the time that frame arrives. Nothing in
     * the build checks that order, and swapping the two statements would leave every existing assertion green
     * while making the promise "a cancel leaves nothing behind" something the peer can no longer rely on when
     * it reads its own directory. So the check samples the workspace at the instant the reply is emitted, which
     * is the only moment the order is observable at all.
     */
    @Test
    void aCancelIsAnsweredOnlyAfterTheBytesItWasToldToForgetAreGone() throws IOException {
        String id = id();
        open(id, "apps/deploy.jar", FILE.length);
        chunk(id, 0, FILE);
        chunk(id, 1, FILE);

        List<String> atSendTime = new ArrayList<>();
        receiver.handle(
                MsgType.FILE_CANCEL,
                new FileCancel(id, "wrong host"),
                (type, body) -> atSendTime.add("partial=" + Files.exists(workspace.resolve(id + ".partial"))
                        + " sidecar=" + Files.exists(workspace.resolve(id + ".meta"))));

        assertEquals(
                1,
                atSendTime.size(),
                "the cancel owes exactly one terminal frame, and this test reads the"
                        + " disk at the moment it is emitted");
        assertEquals(
                "partial=false sidecar=false",
                atSendTime.get(0),
                "the answer went out while this agent still held the bytes the peer asked it to forget - so a"
                        + " caller that reads its own directory right after hearing about the cancel is racing"
                        + " a delete that has not happened yet");
    }

    /**
     * The same order as the cancel, one step earlier in the protocol: the success frame is the peer's signal
     * that the file may be read, so the rename has to be finished before it goes out. No existing assertion
     * sees this — a contract test can only read the agent's directory after the frame reaches it, which is
     * after both statements have run, so swapping them would leave every one of those green while the answer
     * started to arrive ahead of the file it announces.
     */
    @Test
    void aSucceededTransferIsPublishedBeforeTheAnswerThatSaysItLanded() throws IOException {
        String id = id();
        open(id, "apps/deploy.jar", FILE.length);
        for (int index = 0; index < 5; index++) {
            chunk(id, index, FILE);
        }

        List<String> atSendTime = new ArrayList<>();
        receiver.handle(
                MsgType.FILE_CLOSE,
                new FileClose(id, FILE.length, FILE_DIGEST),
                (type, body) -> atSendTime.add("partial=" + Files.exists(workspace.resolve(id + ".partial"))
                        + " sidecar=" + Files.exists(workspace.resolve(id + ".meta"))
                        + " file=" + Files.exists(root.resolve("apps/deploy.jar"))));

        assertEquals(
                1,
                atSendTime.size(),
                "a close owes exactly one terminal frame, and this test reads the"
                        + " disk at the moment it is emitted");
        assertEquals(
                "partial=false sidecar=false file=true",
                atSendTime.get(0),
                "the answer that authorises the peer to read the file went out before the publish had put it"
                        + " there, or while the partial it replaces was still on disk");
    }

    /**
     * The third site with the same order: a block that disagrees with its own digest ends the attempt, and
     * ending it means the bytes are gone before the refusal is answered. This is the order the contract test
     * that checks the agent's directory after a tampered block depends on.
     */
    @Test
    void aPoisonedBlockIsDiscardedBeforeTheRefusalIsAnswered() throws IOException {
        String id = id();
        open(id, "apps/deploy.jar", FILE.length);
        chunk(id, 0, FILE);

        byte[] tampered = Arrays.copyOf(slice(1, FILE), CHUNK);
        tampered[0] ^= 0x01;

        List<String> atSendTime = new ArrayList<>();
        receiver.handle(
                MsgType.FILE_CHUNK,
                new FileChunk(id, 1, FileChunk.digestOf(slice(1, FILE)), Base64Bytes.of(tampered)),
                (type, body) -> atSendTime.add("partial=" + Files.exists(workspace.resolve(id + ".partial"))
                        + " sidecar=" + Files.exists(workspace.resolve(id + ".meta"))));

        assertEquals(1, atSendTime.size(), "a poisoned block is terminal, so exactly one answer is owed");
        assertEquals(
                "partial=false sidecar=false",
                atSendTime.get(0),
                "the refusal was answered while this agent still held the half-file the peer was told was gone");
    }

    /**
     * The reverse case: a digest that matches the bytes but was not the one the open agreed to. Neither end
     * can tell the other apart from a network fault, so this is the one rejection that has to be explicit.
     */
    @Test
    void aCloseThatChangesTheAgreedDigestIsRefused() throws IOException {
        String id = id();
        open(id, "apps/deploy.jar", FILE.length);
        for (int index = 0; index < 5; index++) {
            chunk(id, index, FILE);
        }

        replies.clear();
        receiver.handle(
                MsgType.FILE_CLOSE,
                new FileClose(id, FILE.length, FileChunk.digestOf("other".getBytes(StandardCharsets.UTF_8))),
                recorder());

        FileFinished refusal = last(FileFinished.class);
        assertFalse(refusal.succeeded());
        assertEquals(ErrorCode.CONFLICT, refusal.code());
        assertFalse(Files.exists(root.resolve("apps/deploy.jar")));
    }

    @Test
    void aPathTheAgentWillNotWriteIsRefusedAtTheOpen() throws IOException {
        String id = id();
        open(id, "apps/../escape.txt", FILE.length);

        FileFinished refusal = last(FileFinished.class);
        assertFalse(refusal.succeeded());
        assertTrue(refusal.detail().contains(".."), refusal.detail());
        assertEquals(0, receiver.activeTransfers(), "a refused open holds nothing open");
        assertFalse(Files.exists(dir.resolve("escape.txt")));
    }

    @Test
    void aRootTheAgentDoesNotHaveIsRefusedByName() throws IOException {
        String id = id();
        open(id, "secrets/token.txt", FILE.length, "secrets");

        FileFinished refusal = last(FileFinished.class);
        assertFalse(refusal.succeeded());
        assertTrue(refusal.detail().contains("[apps]"), refusal.detail());
    }

    @Test
    void pullIsRefusedUntilThereIsSomethingToPull() {
        String id = id();
        replies.clear();
        receiver.handle(
                MsgType.FILE_OPEN,
                new FileOpen(
                        id,
                        FileDirection.PULL,
                        "apps",
                        "apps/deploy.jar",
                        FILE.length,
                        FILE_DIGEST,
                        CHUNK,
                        false,
                        Instant.now().plus(Duration.ofHours(1))),
                recorder());

        assertEquals(
                ErrorCode.NOT_SUPPORTED,
                last(FileFinished.class).code(),
                "an unimplemented direction is answered, not silently ignored, or the peer waits forever");
    }

    @Test
    void aSecondFileBeyondTheLimitIsRefusedRatherThanHeldOpen() throws IOException {
        for (int count = 0; count < FilePushReceiver.MAX_ACTIVE; count++) {
            open(id(), "apps/file-" + count + ".jar", FILE.length);
        }
        String refused = id();
        open(refused, "apps/one-too-many.jar", FILE.length);

        assertEquals(ErrorCode.RATE_LIMITED, last(FileFinished.class).code());
        assertEquals(FilePushReceiver.MAX_ACTIVE, receiver.activeTransfers());
    }

    /**
     * The answer this receiver owes is a list of block indices, so it grows with the file and shrinks with
     * the block size — and an answer wider than one frame is not a late answer. The container closes the
     * session over it, the sender reports a machine that stopped talking, and nothing on either side names a
     * size. So the geometry is decided at the open, before a partial exists to clean up.
     */
    @Test
    void anOpenWhoseAnswerWouldNotFitOneFrameIsRefusedBeforeAPartialIsCreated() throws IOException {
        String id = id();
        long tooManyBlocks = (long) (FileOpenAck.MAX_MISSING_BLOCKS + 1) * 4096;

        replies.clear();
        receiver.handle(
                MsgType.FILE_OPEN,
                new FileOpen(
                        id,
                        FileDirection.PUSH,
                        "apps",
                        "apps/huge.jar",
                        tooManyBlocks,
                        FILE_DIGEST,
                        4096,
                        false,
                        Instant.now().plus(Duration.ofHours(1))),
                recorder());

        FileFinished refused = last(FileFinished.class);
        assertFalse(refused.succeeded(), refused.detail());
        assertEquals(
                ErrorCode.TOO_LARGE,
                refused.code(),
                "a size is answered as a size, not as a bad path or a timeout: " + refused.detail());
        assertTrue(
                refused.detail().contains(Integer.toString(FileOpenAck.MAX_MISSING_BLOCKS + 1)),
                "the refusal says how many blocks were asked for: " + refused.detail());
        assertTrue(
                refused.detail().contains("At least"),
                "and says what block size would have fitted: " + refused.detail());
        assertTrue(
                replies.stream().noneMatch(reply -> reply.type() == MsgType.FILE_OPEN_ACK),
                "no acknowledgement of a file it will not hold: " + replies);
        assertEquals(0, receiver.activeTransfers(), "and nothing was opened to be swept later");
        assertFalse(Files.exists(workspace.resolve(id + ".partial")), "no partial for a refused open");
    }

    /**
     * The limit is a limit, not a cliff the legal side of falls off: a file that needs exactly as many blocks
     * as can be acknowledged is answered with all of them.
     */
    @Test
    void anOpenAtTheLimitIsAnsweredWithEveryBlockItNeeds() {
        String id = id();
        replies.clear();
        receiver.handle(
                MsgType.FILE_OPEN,
                new FileOpen(
                        id,
                        FileDirection.PUSH,
                        "apps",
                        "apps/at-the-limit.jar",
                        (long) FileOpenAck.MAX_MISSING_BLOCKS * CHUNK,
                        FILE_DIGEST,
                        CHUNK,
                        false,
                        Instant.now().plus(Duration.ofHours(1))),
                recorder());

        assertEquals(
                FileOpenAck.MAX_MISSING_BLOCKS,
                last(FileOpenAck.class).missingBlocks().size(),
                "the widest answer the protocol allows is still one the frame carries");
    }

    @Test
    void aBlockForATransferNobodyOpenedIsRefusedNotBuffered() {
        String stranger = id();
        replies.clear();
        receiver.handle(
                MsgType.FILE_CHUNK,
                new FileChunk(stranger, 0, FileChunk.digestOf(slice(0, FILE)), Base64Bytes.of(slice(0, FILE))),
                recorder());

        assertEquals(ErrorCode.NOT_FOUND, last(FileFinished.class).code());
    }

    /**
     * A session that drops must not leak file handles, and must not delete the bytes a resume depends on.
     */
    @Test
    void aDroppedSessionClosesHandlesAndKeepsThePartialForTheNextOne() throws IOException {
        String id = id();
        open(id, "apps/deploy.jar", FILE.length);
        chunk(id, 0, FILE);

        receiver.sessionEnded();

        assertEquals(0, receiver.activeTransfers());
        assertTrue(Files.exists(workspace.resolve(id + ".partial")), "the received bytes survive the drop");
        assertEquals(List.of(1, 2, 3, 4), resume(id, "apps/deploy.jar", FILE.length));
    }

    @Test
    void anExpiryIsHonouredAndActiveTransfersAreNeverCollectedFromUnderneath() throws IOException {
        String id = id();
        open(id, "apps/deploy.jar", FILE.length);
        chunk(id, 0, FILE);

        assertEquals(
                0,
                receiver.sweep(Instant.now().plus(Duration.ofDays(2))),
                "a transfer in flight is not somebody else's garbage");

        receiver.sessionEnded();
        assertEquals(
                1,
                receiver.sweep(Instant.now().plus(Duration.ofDays(2))),
                "with the session gone, the expired partial is collectable");
        assertFalse(Files.exists(workspace.resolve(id + ".partial")));
    }

    @Test
    void anAgentWithoutConfiguredRootsDoesNotOfferFiles() {
        FilePushReceiver withoutRoots = FilePushReceiver.disabled();

        assertFalse(withoutRoots.canAcceptFiles());
        replies.clear();
        withoutRoots.handle(
                MsgType.FILE_OPEN,
                new FileOpen(
                        id(),
                        FileDirection.PUSH,
                        "apps",
                        "a.jar",
                        FILE.length,
                        FILE_DIGEST,
                        CHUNK,
                        false,
                        Instant.now().plus(Duration.ofHours(1))),
                recorder());
        assertFalse(last(FileFinished.class).succeeded(), "and an open that arrives anyway is refused");
    }

    /**
     * The difference between this frame and a dead link, stated on disk. A dropped session keeps the partial
     * because a later session may want it; a cancel is the owner of the transfer saying no later session is
     * coming, so keeping those bytes would be hoarding a stranger's half-file for a resume nobody will ask
     * for. The sidecar goes too — a resume reads it, and a transfer with no sidecar cannot be resumed even by
     * somebody who did mean to.
     */
    @Test
    void aCancelDeletesThePartialThatADroppedLinkWouldHaveKept() throws IOException {
        String id = id();
        open(id, "apps/deploy.jar", FILE.length);
        chunk(id, 0, FILE);
        chunk(id, 1, FILE);
        assertTrue(Files.exists(workspace.resolve(id + ".partial")), "two blocks have landed");

        replies.clear();
        receiver.handle(MsgType.FILE_CANCEL, new FileCancel(id, "wrong host"), recorder());

        FileFinished terminal = last(FileFinished.class);
        assertFalse(terminal.succeeded());
        assertEquals(ErrorCode.CANCELLED, terminal.code());
        assertEquals("wrong host", terminal.detail(), "the reason the peer gave is the reason on the record");
        assertEquals(0, receiver.activeTransfers());
        assertFalse(Files.exists(workspace.resolve(id + ".partial")));
        assertFalse(
                Files.exists(workspace.resolve(id + ".meta")),
                "a sidecar left behind is an invitation to resume a transfer that was cancelled");
        assertFalse(Files.exists(root.resolve("apps/deploy.jar")));
    }

    /**
     * Answering a cancel nobody has open is the whole point of the terminal frame: the sender asked this side
     * to stop and forget, and silence would turn that into a timeout thirty seconds later, with the operator
     * unable to tell a machine that refused from a machine that is gone.
     */
    @Test
    void aCancelForATransferNobodyOpenedIsStillAnswered() throws IOException {
        String stranger = id();
        replies.clear();
        receiver.handle(MsgType.FILE_CANCEL, new FileCancel(stranger, "changed my mind"), recorder());

        FileFinished terminal = last(FileFinished.class);
        assertFalse(terminal.succeeded());
        assertEquals(ErrorCode.CANCELLED, terminal.code());
        assertTrue(terminal.detail().contains("nothing open here"), terminal.detail());
        assertEquals(0, receiver.activeTransfers());

        // A cancel that matched nothing leaves nothing broken behind it: the next real open is admitted.
        String id = id();
        open(id, "apps/deploy.jar", FILE.length);
        assertEquals(5, last(FileOpenAck.class).missingBlocks().size());
    }

    /**
     * The fact carried in the heartbeat: a push this agent published is remembered until its own expiry,
     * so the control plane can close a row whose driver died after the bytes landed.
     */
    @Test
    void aPublishedTransferIsRememberedForTheHeartbeat() throws IOException {
        String id = id();
        open(id, "apps/deploy.jar", FILE.length);
        for (int index = 0; index < 5; index++) {
            chunk(id, index, FILE);
        }
        close(id);

        assertTrue(last(FileFinished.class).succeeded());
        assertEquals(
                List.of(id),
                receiver.completedTransferIds(),
                "a published file is the one fact the heartbeat owes: the row may still say IN_FLIGHT");
    }

    /** Only a publish counts. A transfer that ended half-received or cancelled is a different orphan. */
    @Test
    void anUnfinishedTransferIsNotReportedCompleted() throws IOException {
        String half = id();
        open(half, "apps/half.jar", FILE.length);
        chunk(half, 0, FILE);
        close(half);
        assertFalse(last(FileFinished.class).succeeded(), "the file was never whole, so nothing is published");

        String cancelled = id();
        open(cancelled, "apps/cancelled.jar", FILE.length);
        chunk(cancelled, 0, FILE);
        receiver.handle(MsgType.FILE_CANCEL, new FileCancel(cancelled, "changed my mind"), recorder());

        assertEquals(
                List.of(),
                receiver.completedTransferIds(),
                "half-received and cancelled transfers must never be reconciled as delivered");
    }

    /** The completion is remembered across a dropped session: the file is on disk, the fact does not end. */
    @Test
    void aDroppedSessionDoesNotForgetWhatWasPublished() throws IOException {
        String id = id();
        open(id, "apps/deploy.jar", FILE.length);
        for (int index = 0; index < 5; index++) {
            chunk(id, index, FILE);
        }
        close(id);

        receiver.sessionEnded();

        assertEquals(
                List.of(id),
                receiver.completedTransferIds(),
                "the session ending does not un-publish the file; the next session still owes the report");
    }

    /** The completion is bounded by the transfer's own expiry window, folded into the existing sweep. */
    @Test
    void anExpiredCompletionIsSweptFromTheHeartbeatList() throws IOException {
        String id = id();
        open(id, "apps/deploy.jar", FILE.length);
        for (int index = 0; index < 5; index++) {
            chunk(id, index, FILE);
        }
        close(id);
        assertEquals(List.of(id), receiver.completedTransferIds());

        receiver.sweep(Instant.now().plus(Duration.ofDays(2)));

        assertEquals(
                List.of(),
                receiver.completedTransferIds(),
                "a completion older than the transfer window is no longer evidence, same as its partial");
    }

    /** The width guard: a machine completing faster than the platform reconciles cannot grow the beat forever. */
    @Test
    void theCompletedListIsBounded() throws IOException {
        for (int count = 0; count < FilePushReceiver.MAX_COMPLETED + 1; count++) {
            String id = id();
            open(id, "apps/file-" + count + ".jar", FILE.length);
            for (int index = 0; index < 5; index++) {
                chunk(id, index, FILE);
            }
            close(id);
        }

        assertEquals(
                FilePushReceiver.MAX_COMPLETED,
                receiver.completedTransferIds().size(),
                "the heartbeat list is capped, so one busy machine cannot make every beat unbounded");
    }

    /**
     * The three threads that reach this object in production, deliberately at the same time: the listener
     * publishes transfers, the heartbeat thread reads the published ids for the next beat, and the connect
     * path sweeps expired ones before it dials. Both maps are insertion-ordered and not thread-safe, so
     * before they were guarded this raced — and the failure was invisible: a beat dying of a concurrent
     * modification inside the daemon's own catch logs at DEBUG and leaves a live machine reading as offline,
     * or the beat simply never carries the id the platform is waiting to reconcile.
     *
     * <p>The contention comes from the width guard, not from expiry: more transfers than {@code MAX_COMPLETED}
     * are published, so every publish after the cap evicts the eldest while the beat is iterating the same
     * map. Expiry is deliberately long — a short one makes the sweeper collect partials of transfers the
     * spinning threads have starved, which is a fixture artefact and not the race under test.
     */
    @Test
    void theBeatReadsPublishedIdsWhileTheListenerPublishesAndTheConnectPathSweeps() throws Exception {
        int transfers = FilePushReceiver.MAX_COMPLETED * 2 + 40;
        Duration life = Duration.ofHours(1);
        CyclicBarrier start = new CyclicBarrier(3);
        CountDownLatch publishing = new CountDownLatch(1);
        AtomicReference<Throwable> readerFailure = new AtomicReference<>();
        AtomicReference<Throwable> sweeperFailure = new AtomicReference<>();
        AtomicInteger reads = new AtomicInteger();
        AtomicInteger sweeps = new AtomicInteger();
        List<String> refusals = new ArrayList<>();

        Thread reader = new Thread(
                () -> {
                    try {
                        start.await();
                        while (publishing.getCount() > 0) {
                            receiver.completedTransferIds();
                            reads.incrementAndGet();
                            // Yield: a bare spin starves the writer, whose transfers then outlive their own expiry
                            // and get collected mid-flight. That would be a fixture artefact, not the race under test.
                            LockSupport.parkNanos(200_000L);
                        }
                    } catch (Throwable failure) {
                        readerFailure.set(failure);
                    }
                },
                "test-beat");
        Thread sweeper = new Thread(
                () -> {
                    try {
                        start.await();
                        while (publishing.getCount() > 0) {
                            receiver.sweep(Instant.now());
                            sweeps.incrementAndGet();
                            LockSupport.parkNanos(200_000L);
                        }
                    } catch (Throwable failure) {
                        sweeperFailure.set(failure);
                    }
                },
                "test-connect-sweep");
        reader.start();
        sweeper.start();

        try {
            start.await();
            for (int count = 0; count < transfers; count++) {
                String id = id();
                replies.clear();
                receiver.handle(
                        MsgType.FILE_OPEN,
                        new FileOpen(
                                id,
                                FileDirection.PUSH,
                                "apps",
                                "apps/race-" + count + ".jar",
                                FILE.length,
                                FILE_DIGEST,
                                CHUNK,
                                false,
                                Instant.now().plus(life)),
                        recorder());
                for (int index = 0; index < 5; index++) {
                    chunk(id, index, FILE);
                }
                close(id);
                if (!last(FileFinished.class).succeeded()) {
                    refusals.add(last(FileFinished.class).code() + ": "
                            + last(FileFinished.class).detail());
                }
            }
        } finally {
            publishing.countDown();
            reader.join(20_000);
            sweeper.join(20_000);
        }

        assertNull(readerFailure.get(), "the heartbeat thread must not die reading the published ids");
        assertNull(sweeperFailure.get(), "the connect path must not die sweeping them");
        assertEquals(List.of(), refusals, "every transfer still lands while the other two threads are running");
        assertTrue(
                reads.get() > 0 && sweeps.get() > 0,
                "the two readers really ran: reads=" + reads.get() + " sweeps=" + sweeps.get());
    }

    /**
     * A block index outside the open geometry is refused and the transfer is discarded: a peer that counts
     * blocks differently must not be able to write past the size the open agreed.
     */
    @Test
    void aBlockOutsideTheAgreedGeometryIsRefusedAndDiscardsTheTransfer() {
        String id = id();
        open(id, "apps/deploy.jar", CHUNK);
        // The helper slices like the whole file would; two blocks' worth lets index 1 carry real bytes while
        // still lying past the one-block geometry the open agreed.
        chunk(id, 1, new byte[CHUNK * 2]);

        assertEquals(ErrorCode.INVALID_REQUEST, last(FileFinished.class).code());
        chunk(id, 0, new byte[CHUNK]);
        assertEquals(
                ErrorCode.NOT_FOUND,
                last(FileFinished.class).code(),
                "the refused transfer is gone, so a retry opens clean rather than resuming damaged bytes");
    }

    private String id() {
        return UUID.randomUUID().toString();
    }

    private void open(String id, String relativePath, long size) {
        open(id, relativePath, size, "apps");
    }

    private void open(String id, String relativePath, long size, String rootId) {
        replies.clear();
        receiver.handle(
                MsgType.FILE_OPEN,
                new FileOpen(
                        id,
                        FileDirection.PUSH,
                        rootId,
                        relativePath,
                        size,
                        FILE_DIGEST,
                        CHUNK,
                        false,
                        Instant.now().plus(Duration.ofHours(1))),
                recorder());
    }

    private List<Integer> resume(String id, String relativePath, long size) {
        open(id, relativePath, size);
        return last(FileOpenAck.class).missingBlocks();
    }

    private void chunk(String id, int index, byte[] content) {
        byte[] block = slice(index, content);
        replies.clear();
        receiver.handle(
                MsgType.FILE_CHUNK,
                new FileChunk(id, index, FileChunk.digestOf(block), Base64Bytes.of(block)),
                recorder());
    }

    private void close(String id) {
        replies.clear();
        receiver.handle(MsgType.FILE_CLOSE, new FileClose(id, FILE.length, FILE_DIGEST), recorder());
    }

    /**
     * The collector deletes files it cannot resume by name, so the blast radius became a boundary
     * worth pinning: it may only ever look inside its own workspace. A file named like a leftover that sits
     * beside it belongs to somebody else.
     */
    @Test
    void aSweepCollectsItsOwnWorkspaceAndNothingBesideIt() throws IOException {
        Path data = dir.resolve("agent-data");
        Path inside =
                Files.createDirectories(PartialTransfer.workspaceUnder(data)).resolve("aaa-1111.partial");
        Files.write(inside, new byte[] {1});
        Path beside = Files.write(data.resolve("bbb-2222.partial"), new byte[] {1});
        AgentFileRoles roles =
                AgentFileRoles.open(FileRoots.parse("apps=" + root, FileRoots.DEFAULT_MAX_FILE_BYTES), data);

        assertEquals(1, roles.sweepExpired(Instant.now().plus(Duration.ofDays(1))));
        assertFalse(Files.exists(inside), "a stale leftover inside the workspace is collected");
        assertTrue(Files.exists(beside), "a file beside the workspace is none of the collector's business");
    }

    private TransferSink recorder() {
        return (type, body) -> replies.add(new Recorded(type, body));
    }

    private <T> T last(Class<T> type) {
        for (int index = replies.size() - 1; index >= 0; index--) {
            if (type.isInstance(replies.get(index).body())) {
                return type.cast(replies.get(index).body());
            }
        }
        throw new AssertionError("no " + type.getSimpleName() + " reply was sent; saw " + replies);
    }

    private static byte[] slice(int index, byte[] content) {
        int from = index * CHUNK;
        return Arrays.copyOfRange(content, from, Math.min(from + CHUNK, content.length));
    }

    private static byte[] pattern(int length) {
        byte[] content = new byte[length];
        for (int index = 0; index < length; index++) {
            content[index] = (byte) ('0' + index % 10);
        }
        return content;
    }

    private static void assertArrayEquals(byte[] expected, byte[] actual) {
        Assertions.assertArrayEquals(expected, actual);
    }

    private record Recorded(MsgType type, Object body) {}
}
