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

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.FileAck;
import com.lightningpom.protocol.FileCancel;
import com.lightningpom.protocol.FileChunk;
import com.lightningpom.protocol.FileClose;
import com.lightningpom.protocol.FileFinished;
import com.lightningpom.protocol.FilePullAvailable;
import com.lightningpom.protocol.FilePullRequest;
import com.lightningpom.protocol.MsgType;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The agent answering a request for one of its own files.
 *
 * <p>The point of these tests is that every question gets an answer. A peer that hears nothing back cannot
 * tell a refused path from a dead machine, so it has to wait for its own deadline — and that is how the old
 * LightningPom's "extremely likely" upload failures looked from the outside.
 */
class FilePullServingTest {

    private static final int CHUNK = 8;
    private static final byte[] FILE = "0123456789abcdef0123456789abcdef01234567".getBytes(StandardCharsets.UTF_8);

    @TempDir
    Path dir;

    private Path root;
    private FilePullServing serving;
    private final CopyOnWriteArrayList<Object> replies = new CopyOnWriteArrayList<>();

    @BeforeEach
    void exposeOneRoot() throws IOException {
        root = Files.createDirectories(dir.resolve("root"));
        serving = new FilePullServing(FileRoots.parse("apps=" + root, 1L << 20));
        replies.clear();
    }

    @Test
    void anAvailableFileIsAnnouncedWithItsSizeAndWholeDigest() throws IOException {
        Files.write(root.resolve("bin.txt"), FILE);

        askFor("bin.txt");

        FilePullAvailable available = awaitReply(FilePullAvailable.class);
        assertEquals(FILE.length, available.sizeBytes(), "the size the requester cannot know for itself");
        assertEquals(5, available.blockCount());
        assertEquals(64, available.sha256().toHex().length(), "a SHA-256, not a shorter stand-in");
        assertEquals(CHUNK, available.chunkBytes());
    }

    @Test
    void blocksLeaveOnlyAsThePeerAcknowledgesAndTheTransferThenCloses() throws IOException {
        Files.write(root.resolve("bin.txt"), FILE);
        String transferId = askFor("bin.txt");
        FilePullAvailable available = awaitReply(FilePullAvailable.class);

        // Nothing may go out beyond the window without an ack, and the window is what keeps a slow peer
        // from being buried in blocks it has not verified.
        awaitReply(FileChunk.class);
        for (int index = 1; index < 5; index++) {
            serving.handle(
                    MsgType.FILE_ACK, new FileAck(transferId, index - 1, (long) (index - 1) * CHUNK), recorder());
            FileChunk block = awaitReply(FileChunk.class);
            assertEquals(index, block.index(), "blocks go out in order, one per opened window");
            assertTrue(block.digestMatches(block.data().bytes()), "each block carries the digest of its own bytes");
        }

        FileClose closing = awaitReply(FileClose.class);
        assertEquals(FILE.length, closing.totalBytes());
        assertEquals(available.sha256(), closing.sha256(), "the close declares the digest the announcement declared");
    }

    @Test
    void aPathThatClimbsOutOfTheRootIsRefusedWithAReason() {
        askFor("../outside.txt");

        FileFinished refusal = awaitReply(FileFinished.class);
        assertFalse(refusal.succeeded());
        assertTrue(refusal.detail().contains(".."), refusal.detail());
        assertEquals(0, serving.activeTransfers(), "a refused pull holds nothing open");
    }

    @Test
    void aFileThatIsNotThereIsRefusedRatherThanAnsweredWithNothing() {
        askFor("never-written.txt");

        FileFinished refusal = awaitReply(FileFinished.class);
        assertFalse(refusal.succeeded());
        assertTrue(refusal.detail().contains("no such file"), refusal.detail());
    }

    @Test
    void anAgentWithoutRootsSaysSoInsteadOfGoingQuiet() {
        FilePullServing withoutRoots = new FilePullServing(FileRoots.disabled());
        replies.clear();
        withoutRoots.handle(MsgType.FILE_PULL_REQUEST, pullRequest("bin.txt"), recorder());

        assertEquals(ErrorCode.NOT_SUPPORTED, awaitReply(FileFinished.class).code());
    }

    @Test
    void aPeerThatNeverAcknowledgesIsNotWaitedOnForever(@TempDir Path ignored) throws IOException {
        Files.write(root.resolve("bin.txt"), FILE);
        askFor("bin.txt");

        // Let the sender run: it must stop at its window instead of queueing the whole file.
        long deadline = System.currentTimeMillis() + 2_000;
        int sent;
        do {
            sent = (int) replies.stream().filter(FileChunk.class::isInstance).count();
        } while (sent < FilePullServing.MAX_IN_FLIGHT && System.currentTimeMillis() < deadline);

        assertTrue(
                sent >= 1 && sent <= FilePullServing.MAX_IN_FLIGHT,
                "the sender stops at its window instead of flooding: " + sent);
        assertTrue(Files.exists(root.resolve("bin.txt")), "reading must not disturb the file itself");
    }

    @Test
    void aDroppedSessionEndsEveryOpenPull() throws IOException {
        Files.write(root.resolve("bin.txt"), FILE);
        askFor("bin.txt");
        awaitReply(FileChunk.class);
        assertTrue(serving.activeTransfers() > 0, "a pull is in flight");

        serving.sessionEnded();

        assertEquals(0, serving.activeTransfers(), "nothing is served into a session that has gone");
    }

    /**
     * A pull the requester no longer wants. The sender is parked on its window at this moment — every block
     * it may send without an answer has already gone out — so this is the case that would otherwise leave a
     * thread holding an open file handle for the whole reply deadline.
     *
     * <p>Nothing is answered back, which is the asymmetry with the push side and is asserted here rather than
     * left to a comment: the control plane is the one that both asked and decided to stop, and a frame telling
     * it what it just did would arrive as a surprise terminal event on a transfer it already closed.
     */
    @Test
    void aCancelEndsThePullAndSendsNothingMore() throws Exception {
        Files.write(root.resolve("bin.txt"), FILE);
        String transferId = askFor("bin.txt");
        awaitReply(FilePullAvailable.class);
        awaitWindowFull();

        replies.clear();
        serving.handle(MsgType.FILE_CANCEL, new FileCancel(transferId, "the operator changed their mind"), recorder());

        assertEquals(0, serving.activeTransfers(), "a cancelled pull stops being an open pull");
        assertTrue(replies.isEmpty(), "and it answers nothing back: " + replies);

        // Acks for a dead pull go nowhere; a sender that had merely paused at its window would take them and
        // carry on shipping a file nobody asked for any more.
        for (int index = 0; index < FilePullServing.MAX_IN_FLIGHT; index++) {
            serving.handle(MsgType.FILE_ACK, new FileAck(transferId, index, (long) (index + 1) * CHUNK), recorder());
        }
        // "No ack restarts the pull" is an absence, so it is observed over a window instead of sampled once.
        await().during(Duration.ofMillis(200))
                .atMost(Duration.ofMillis(500))
                .alias("a cancelled pull does not restart because an ack turned up: " + replies)
                .until(() -> replies.isEmpty());
        assertTrue(replies.isEmpty(), "a cancelled pull does not restart because an ack turned up: " + replies);
        assertTrue(Files.exists(root.resolve("bin.txt")), "cancelling a pull deletes nothing on the agent's disk");
    }

    /**
     * A cancel for an id this agent is not serving is not an error to report: the requester has already moved
     * on, and inventing a reply for a transfer nobody owns is how two ends start disagreeing about which
     * transfers exist.
     */
    @Test
    void aCancelForAnUnknownPullIsIgnoredRatherThanAnswered() {
        replies.clear();
        serving.handle(MsgType.FILE_CANCEL, new FileCancel(UUID.randomUUID().toString(), "stranger"), recorder());

        assertTrue(replies.isEmpty(), "a pull that was never here has nothing to say: " + replies);
        assertEquals(0, serving.activeTransfers());
    }

    private String askFor(String relativePath) {
        FilePullRequest request = pullRequest(relativePath);
        serving.handle(MsgType.FILE_PULL_REQUEST, request, recorder());
        return request.transferId();
    }

    /**
     * Waits until the sender has shipped everything it may send without an answer, because from here on it is
     * parked — which is the only state a cancel has to be able to interrupt.
     *
     * <p>Three, not four: the window counts the block about to go, so the fourth is the one that needs a
     * reply first. The push direction does the same arithmetic, which is the point of sharing the constant.
     */
    private void awaitWindowFull() {
        int parkedAfter = FilePullServing.MAX_IN_FLIGHT - 1;
        await().atMost(Duration.ofSeconds(5))
                .pollInterval(Duration.ofMillis(5))
                .alias("the pull window fills")
                .until(() -> chunksSent() >= parkedAfter);
        assertEquals(parkedAfter, chunksSent(), "the window is full and the sender is waiting for an ack");
    }

    private int chunksSent() {
        return (int) replies.stream().filter(FileChunk.class::isInstance).count();
    }

    private static FilePullRequest pullRequest(String relativePath) {
        return new FilePullRequest(
                UUID.randomUUID().toString(),
                "apps",
                relativePath,
                CHUNK,
                Instant.now().plus(Duration.ofHours(1)));
    }

    private TransferSink recorder() {
        return (type, body) -> replies.add(body);
    }

    /**
     * The pull sender runs on its own thread, so a test waits for the frame rather than sleeping a fixed
     * time and hoping.
     */
    private <T> T awaitReply(Class<T> type) {
        await().atMost(Duration.ofSeconds(5))
                .pollInterval(Duration.ofMillis(5))
                .alias("a " + type.getSimpleName() + " reply")
                .until(() -> replies.stream().anyMatch(type::isInstance));
        Object matching = replies.stream()
                .filter(type::isInstance)
                .findFirst()
                .orElseThrow(
                        () -> new AssertionError("no " + type.getSimpleName() + " was sent; replies were " + replies));
        replies.remove(matching);
        return type.cast(matching);
    }
}
