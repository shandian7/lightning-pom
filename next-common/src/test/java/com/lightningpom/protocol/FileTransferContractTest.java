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
package com.lightningpom.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The file-transfer frames, checked as a contract rather than as code: what a peer may claim, and what the
 * receiving side is allowed to take on faith.
 */
class FileTransferContractTest {

    private static final String TRANSFER = "6f1c9a2e-0000-4000-8000-000000000001";
    private static final OpaqueBytes DIGEST = OpaqueBytes.of(new byte[32]);
    private static final Instant EXPIRY = Instant.parse("2026-11-02T12:00:00Z");

    @Test
    void blockCountIsTheSameArithmeticOnBothEnds() {
        assertEquals(1, open(10, 128).blockCount());
        assertEquals(5, open(40, 8).blockCount());
        assertEquals(4, open(28, 8).blockCount(), "a short tail is still a block");
        assertEquals(320, open(40 * 1024 * 1024, 128 * 1024).blockCount());
    }

    @Test
    void anOpenThatCannotBeHeldIsRejectedWhereItIsWritten() {
        assertThrows(IllegalArgumentException.class, () -> open(0, 128), "an empty file is not a transfer");
        assertThrows(IllegalArgumentException.class, () -> open(-1, 128));
        assertThrows(IllegalArgumentException.class, () -> open(10, 0));
        assertThrows(
                IllegalArgumentException.class,
                () -> open(10, FileOpen.MAX_CHUNK_BYTES + 1),
                "a chunk that cannot fit a frame is refused before any byte moves");
        assertThrows(
                IllegalArgumentException.class,
                () -> new FileOpen(
                        TRANSFER,
                        FileDirection.PUSH,
                        "apps",
                        "a.txt",
                        10,
                        OpaqueBytes.of(new byte[16]),
                        128,
                        false,
                        EXPIRY),
                "a digest that is not SHA-256 is not a digest");
    }

    /**
     * The transfer id becomes a filename on the agent's disk, so it is checked here as well as there: the
     * wire should not be able to offer {@code ../} even to a receiver that forgets to look.
     */
    @Test
    void aTransferIdThatCouldBecomeAPathIsRejected() {
        for (String candidate : List.of("../escape", "a b", "", "x".repeat(65))) {
            String id = candidate;
            assertThrows(
                    IllegalArgumentException.class,
                    () -> new FileOpen(id, FileDirection.PUSH, "apps", "a.txt", 10, DIGEST, 128, false, EXPIRY),
                    "accepted '" + id + "' as an id");
        }
    }

    @Test
    void anAbsolutePathNeverAppearsOnTheWire() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new FileOpen(TRANSFER, FileDirection.PUSH, "apps", null, 10, DIGEST, 128, false, EXPIRY));
        assertThrows(
                IllegalArgumentException.class,
                () -> new FileOpen(TRANSFER, FileDirection.PUSH, "apps", "a\0b", 10, DIGEST, 128, false, EXPIRY));
        assertThrows(
                IllegalArgumentException.class,
                () -> new FileOpen(TRANSFER, FileDirection.PUSH, " ", "a.txt", 10, DIGEST, 128, false, EXPIRY));
    }

    /**
     * The ack carries only what the receiver knows that the sender cannot: which blocks are already on its
     * disk. There is no accepted-chunk field to negotiate, because the receiver built the partial file with
     * the size the open declared, and a second number for the same fact could only ever be a lie or a trap.
     */
    @Test
    void theOpenAckCarriesTheHolesAndNothingElse() {
        FileOpenAck ack = new FileOpenAck(TRANSFER, List.of(2, 5));

        assertEquals(List.of(2, 5), ack.missingBlocks());
        assertThrows(IllegalArgumentException.class, () -> new FileOpenAck(TRANSFER, List.of(-1)));
        assertThrows(NullPointerException.class, () -> new FileOpenAck(null, List.of()));
    }

    @Test
    void anAckWithoutTheListFieldStillMeansNothingMissing() {
        assertEquals(
                List.of(),
                new FileOpenAck(TRANSFER, null).missingBlocks(),
                "a peer written before the field existed must not be a broken frame");
    }

    /**
     * The hole list is the only field in the protocol whose size is not bounded by the record's own shape,
     * so it is bounded here by the frame it has to travel in: an acknowledgement nobody can send is not a
     * delayed answer, it is a session the container closes over it.
     */
    @Test
    void anAckNamingMoreBlocksThanOneFrameHoldsIsNotConstructible() {
        List<Integer> atTheLimit = indices(FileOpenAck.MAX_MISSING_BLOCKS);
        assertEquals(
                FileOpenAck.MAX_MISSING_BLOCKS,
                new FileOpenAck(TRANSFER, atTheLimit).missingBlocks().size(),
                "the limit itself is answerable, so it has to be constructible");

        List<Integer> onePast = indices(FileOpenAck.MAX_MISSING_BLOCKS + 1);
        IllegalArgumentException refused =
                assertThrows(IllegalArgumentException.class, () -> new FileOpenAck(TRANSFER, onePast));
        assertTrue(
                refused.getMessage().contains(Integer.toString(FileOpenAck.MAX_MISSING_BLOCKS + 1)),
                "the refusal says how many were asked for: " + refused.getMessage());
        assertTrue(
                refused.getMessage().contains(Integer.toString(FileOpenAck.MAX_MISSING_BLOCKS)),
                "and what the limit is: " + refused.getMessage());
    }

    /**
     * The id becomes a file name on the peer's disk in every other transfer frame, and this one is no
     * exception — it is the frame that names which blocks of that file are missing.
     */
    @Test
    void anAckIdThatCouldBecomeAPathIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new FileOpenAck("../escape", List.of(0)));
        assertThrows(IllegalArgumentException.class, () -> new FileOpenAck("x".repeat(65), List.of(0)));
    }

    /**
     * Whether an answer can be framed at all is decidable from the open alone — the sender chose the block
     * size and the file's size is declared — so both ends are owed the same sentence rather than each
     * inventing one after the session has already been lost.
     */
    @Test
    void anOpenSaysForItselfWhetherItsAnswerWouldFitTheFrame() {
        assertTrue(
                open((long) FileOpenAck.MAX_MISSING_BLOCKS * 4096, 4096)
                        .acknowledgementTooWide()
                        .isEmpty(),
                "exactly the limit of blocks is answerable");
        assertTrue(
                open(45_001L * 4096, 4096).acknowledgementTooWide().isPresent(),
                "one block more is not, at the same block size");

        String reason = open(45_001L * 4096, 4096).acknowledgementTooWide().orElseThrow();
        assertTrue(reason.contains("45001"), "the reason names the block count it refused: " + reason);
        assertTrue(reason.contains(Integer.toString(FileOpenAck.MAX_MISSING_BLOCKS)), "and the limit: " + reason);
        assertTrue(
                reason.contains("At least 4097 bytes per block"),
                "and the smallest block size that would have answered it: " + reason);

        // A file no allowed block size can carry is told that instead of being given an advice it cannot take.
        String impossible = open((long) (FileOpen.MAX_CHUNK_BYTES + 1) * FileOpenAck.MAX_MISSING_BLOCKS, 4096)
                .acknowledgementTooWide()
                .orElseThrow();
        assertTrue(impossible.contains("No block size this protocol allows"), impossible);
    }

    @Test
    void aChunkCarriesTheDigestOfItsOwnBytesAndNothingElse() {
        byte[] block = "0123456789".getBytes(StandardCharsets.UTF_8);
        FileChunk wrong = new FileChunk(
                TRANSFER,
                3,
                FileChunk.digestOf("something else".getBytes(StandardCharsets.UTF_8)),
                Base64Bytes.of(block));
        FileChunk right = new FileChunk(TRANSFER, 3, FileChunk.digestOf(block), Base64Bytes.of(block));

        assertFalse(wrong.digestMatches(block), "a claimed digest that is not the block's is not a match");
        assertTrue(right.digestMatches(block));
        assertEquals(64, right.sha256().toHex().length(), "a SHA-256 travels as 64 lower-case hex characters");
    }

    @Test
    void anEmptyChunkIsNotSomethingToWrite() {
        assertThrows(
                IllegalArgumentException.class, () -> new FileChunk(TRANSFER, 0, DIGEST, Base64Bytes.of(new byte[0])));
        assertThrows(
                IllegalArgumentException.class,
                () -> new FileChunk(TRANSFER, -1, DIGEST, Base64Bytes.of("a".getBytes(StandardCharsets.UTF_8))));
    }

    /**
     * Content must not leak into logs through a frame description, which is why the payload types report
     * lengths only.
     */
    @Test
    void payloadTypesReportLengthRatherThanContent() {
        String text = "top-secret-bytes";
        assertTrue(
                Base64Bytes.of(text.getBytes(StandardCharsets.UTF_8)).toString().contains(text.length() + " bytes"));
        assertFalse(
                Base64Bytes.of(text.getBytes(StandardCharsets.UTF_8)).toString().contains("top-secret"));
        assertFalse(
                OpaqueBytes.of(text.getBytes(StandardCharsets.UTF_8)).toString().contains("top"));
    }

    @Test
    void base64RoundTripsAndCountsBytesWithoutDecoding() {
        for (int size : new int[] {1, 2, 3, 4, 5, 128, 1_000}) {
            byte[] value = new byte[size];
            Arrays.fill(value, (byte) size);
            Base64Bytes encoded = Base64Bytes.of(value);

            assertEquals(size, encoded.length(), "length computed from the characters alone");
            assertTrue(Arrays.equals(value, encoded.bytes()));
        }
        assertThrows(IllegalArgumentException.class, () -> Base64Bytes.ofBase64("AAA"));
        assertThrows(IllegalArgumentException.class, () -> Base64Bytes.ofBase64("AA%A"));
        assertThrows(IllegalArgumentException.class, () -> Base64Bytes.ofBase64("AA=A"));
    }

    @Test
    void finishedIsTheOnlyTerminalFrameAndSaysWhatHappened() {
        assertTrue(FileFinished.succeeded(TRANSFER).succeeded());
        FileFinished failed = FileFinished.failed(TRANSFER, ErrorCode.NOT_SUPPORTED, "no file roots");

        assertFalse(failed.succeeded());
        assertEquals("no file roots", failed.detail());
        assertEquals(
                "",
                new FileFinished(TRANSFER, ErrorCode.OK, null).detail(),
                "an absent detail is no detail, not the string null");
    }

    @Test
    void closeRepeatsTheDeclarationItMustMatch() {
        assertThrows(IllegalArgumentException.class, () -> new FileClose(TRANSFER, 0, DIGEST));
        assertThrows(IllegalArgumentException.class, () -> new FileClose(TRANSFER, 10, OpaqueBytes.of(new byte[20])));
    }

    /**
     * Codes are the wire contract, so this test exists to make a renumbering fail loudly rather than
     * quietly mis-route a frame between an old agent and a new control plane.
     */
    @Test
    void theFileFramesAppendToTheCodeTableWithoutDisturbingTheOldOnes() {
        assertEquals(
                88,
                MsgType.values().length,
                "nine frames before file transfer, nine added for it, six for docker reads, two for container"
                        + " actions, five for images, one for pull cancellation, four for container logs, six for"
                        + " interactive exec, four for build sessions, one for container builds, four for swarm"
                        + " reads, two for swarm service actions, two for swarm service upserts, four for swarm"
                        + " logs, one for node metrics, two for file deletion, one for SVN builds, two for the SVN"
                        + " revision poll, five for constant services, two for service logs, one for the service"
                        + " snapshot, two for read-only file management, two for the write face, five for agent"
                        + " self-upgrade, one for the cancelled process tree's exit, two for the runner's activity"
                        + " report and its acknowledgement, one for ordered command output, one for a machine's"
                        + " refusal and one for the root-scoped dispatch - the absolute-path shape 2.0 deleted,"
                        + " nothing reused");
        assertEquals(1, MsgType.HELLO.code());
        assertEquals(9, MsgType.ERROR.code());
        assertEquals(10, MsgType.FILE_OPEN.code());
        assertEquals(11, MsgType.FILE_OPEN_ACK.code());
        assertEquals(12, MsgType.FILE_CHUNK.code());
        assertEquals(32, MsgType.DOCKER_PULL_CANCEL.code(), "pull cancellation keeps the code it shipped with");
        assertEquals(33, MsgType.DOCKER_LOG_OPEN.code());
        assertEquals(34, MsgType.DOCKER_LOG_CHUNK.code());
        assertEquals(56, MsgType.SWARM_LOG_OPEN.code(), "swarm logs start at the number the design reserved");
        assertEquals(57, MsgType.SWARM_LOG_CHUNK.code());
        assertEquals(58, MsgType.SWARM_LOG_CLOSE.code());
        assertEquals(59, MsgType.SWARM_LOG_CANCEL.code());
        assertEquals(35, MsgType.DOCKER_LOG_CLOSE.code());
        assertEquals(36, MsgType.DOCKER_LOG_CANCEL.code(), "the newest log frame is appended, never slotted in");
        assertEquals(
                61,
                MsgType.FILE_DELETE_REQUEST.code(),
                "the deletion frames are appended after the metrics frame, never slotted in");
        assertEquals(62, MsgType.FILE_DELETE_RESULT.code());
        assertEquals(37, MsgType.DOCKER_EXEC_OPEN.code());
        assertEquals(38, MsgType.DOCKER_EXEC_OUTPUT.code());
        assertEquals(39, MsgType.DOCKER_EXEC_INPUT.code());
        assertEquals(40, MsgType.DOCKER_EXEC_CLOSE.code());
        assertEquals(41, MsgType.DOCKER_EXEC_EXIT.code());
        assertEquals(42, MsgType.DOCKER_EXEC_CANCEL.code(), "the exec frames keep the codes they shipped with");
        assertEquals(43, MsgType.BUILD_OPEN.code());
        assertEquals(44, MsgType.BUILD_LOG_CHUNK.code());
        assertEquals(45, MsgType.BUILD_END.code());
        assertEquals(46, MsgType.BUILD_CANCEL.code(), "the newest frame is appended, never slotted in");
        assertEquals(47, MsgType.DOCKER_BUILD_OPEN.code());
        assertEquals(91, MsgType.COMMAND_OUTPUT.code(), "command output is appended after pipeline reconciliation");
        assertEquals(MsgType.COMMAND_OUTPUT, MsgType.fromCode(91));
        assertEquals(48, MsgType.SWARM_LIST_REQUEST.code());
        assertEquals(49, MsgType.SWARM_NODES_RESULT.code());
        assertEquals(50, MsgType.SWARM_SERVICES_RESULT.code());
        assertEquals(51, MsgType.SWARM_TASKS_RESULT.code(), "the swarm frames keep the codes they shipped with");
        assertEquals(52, MsgType.SWARM_SERVICE_ACTION_REQUEST.code());
        assertEquals(53, MsgType.SWARM_SERVICE_ACTION_RESULT.code());
        assertEquals(54, MsgType.SWARM_SERVICE_UPSERT_REQUEST.code());
        assertEquals(
                55, MsgType.SWARM_SERVICE_UPSERT_RESULT.code(), "the newest frames are appended, never slotted in");
        assertEquals(13, MsgType.FILE_ACK.code());
        assertEquals(14, MsgType.FILE_CLOSE.code());
        assertEquals(15, MsgType.FILE_FINISHED.code());
        assertEquals(16, MsgType.FILE_PULL_REQUEST.code());
        assertEquals(17, MsgType.FILE_PULL_AVAILABLE.code());
        assertEquals(18, MsgType.FILE_CANCEL.code());
        assertEquals(19, MsgType.DOCKER_LIST_REQUEST.code());
        assertEquals(20, MsgType.DOCKER_CONTAINERS_RESULT.code());
        assertEquals(21, MsgType.DOCKER_IMAGES_RESULT.code());
        assertEquals(22, MsgType.DOCKER_NETWORKS_RESULT.code());
        assertEquals(23, MsgType.DOCKER_VOLUMES_RESULT.code());
        assertEquals(24, MsgType.DOCKER_FAILED.code(), "a failed listing is its own frame, never an ERROR");
        assertEquals(25, MsgType.DOCKER_ACTION_REQUEST.code());
        assertEquals(26, MsgType.DOCKER_ACTION_RESULT.code());
        assertEquals(1007, ErrorCode.NOT_SUPPORTED.code());
        assertEquals(1009, ErrorCode.CANCELLED.code());
        assertEquals(1010, ErrorCode.TOO_LARGE.code(), "the frame-budget refusal is a size, not a bad request");
    }

    /**
     * A cancel reason ends up in an audit detail, and a transfer id ends up as a file name on the peer's
     * disk. Both are therefore refused before they can travel: the reason may not carry a line break, and
     * the id may not carry anything that could be read as a path.
     */
    @Test
    void aCancelCarriesABoundedReasonAndAnIdThatCannotBecomeAPath() {
        assertEquals("stop", new FileCancel(TRANSFER, "stop").reason());
        assertEquals("", new FileCancel(TRANSFER, null).reason());

        assertThrows(IllegalArgumentException.class, () -> new FileCancel("../etc/passwd", "x"));
        assertThrows(IllegalArgumentException.class, () -> new FileCancel(TRANSFER, "line1\r\nline2"));
        assertThrows(IllegalArgumentException.class, () -> new FileCancel(TRANSFER, "nul\u0000"));

        assertEquals(
                FileCancel.MAX_REASON_CHARS,
                new FileCancel(TRANSFER, "y".repeat(FileCancel.MAX_REASON_CHARS * 2))
                        .reason()
                        .length(),
                "a long reason is cut, not rejected: losing a sentence is better than losing the cancel");
    }

    private static List<Integer> indices(int count) {
        List<Integer> indexes = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            indexes.add(index);
        }
        return indexes;
    }

    private static FileOpen open(long sizeBytes, int chunkBytes) {
        return new FileOpen(
                TRANSFER, FileDirection.PUSH, "apps", "apps/new.jar", sizeBytes, DIGEST, chunkBytes, false, EXPIRY);
    }
}
