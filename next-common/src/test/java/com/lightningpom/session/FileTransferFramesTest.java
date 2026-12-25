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
package com.lightningpom.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.protocol.Base64Bytes;
import com.lightningpom.protocol.ErrorCode;
import com.lightningpom.protocol.FileAck;
import com.lightningpom.protocol.FileChunk;
import com.lightningpom.protocol.FileClose;
import com.lightningpom.protocol.FileDirection;
import com.lightningpom.protocol.FileFinished;
import com.lightningpom.protocol.FileOpen;
import com.lightningpom.protocol.FileOpenAck;
import com.lightningpom.protocol.MsgType;
import com.lightningpom.protocol.OpaqueBytes;
import com.lightningpom.protocol.ProtocolVersion;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/**
 * The file frames as they actually cross the wire: encoded by one peer, decoded by the other, and small
 * enough that a block never discovers the frame limit by hitting it.
 */
class FileTransferFramesTest {

    private static final String TRANSFER = "6f1c9a2e-0000-4000-8000-000000000001";
    private static final OpaqueBytes DIGEST = OpaqueBytes.of(new byte[32]);
    private static final Instant NOW = Instant.parse("2026-11-02T10:00:00Z");

    private final FrameCodec codec = new FrameCodec();

    @Test
    void everyFileFrameSurvivesARoundTrip() {
        FileOpen open = new FileOpen(
                TRANSFER, FileDirection.PUSH, "apps", "apps/new.jar", 28, DIGEST, 8, false, NOW.plusSeconds(3600));
        assertEquals(
                FileDirection.PUSH,
                roundTrip(MsgType.FILE_OPEN, open, FileOpen.class).direction());
        assertEquals(28, roundTrip(MsgType.FILE_OPEN, open, FileOpen.class).sizeBytes());

        FileOpenAck ack = new FileOpenAck(TRANSFER, List.of(1, 3));
        assertEquals(
                List.of(1, 3),
                roundTrip(MsgType.FILE_OPEN_ACK, ack, FileOpenAck.class).missingBlocks());

        byte[] block = "01234567".getBytes(StandardCharsets.UTF_8);
        FileChunk chunk = new FileChunk(TRANSFER, 0, FileChunk.digestOf(block), Base64Bytes.of(block));
        FileChunk decoded = roundTrip(MsgType.FILE_CHUNK, chunk, FileChunk.class);
        assertTrue(decoded.digestMatches(block), "the block digest still describes the same bytes");
        assertEquals(block.length, decoded.data().length(), "and the payload survived base64");

        assertEquals(
                12_345L,
                roundTrip(MsgType.FILE_ACK, new FileAck(TRANSFER, 7, 12_345L), FileAck.class)
                        .bytesReceived());
        assertEquals(
                7,
                roundTrip(MsgType.FILE_ACK, new FileAck(TRANSFER, 7, 12_345L), FileAck.class)
                        .throughIndex());

        assertEquals(
                28L,
                roundTrip(MsgType.FILE_CLOSE, new FileClose(TRANSFER, 28, DIGEST), FileClose.class)
                        .totalBytes());
        assertTrue(roundTrip(MsgType.FILE_FINISHED, FileFinished.succeeded(TRANSFER), FileFinished.class)
                .succeeded());
        assertEquals(
                ErrorCode.NOT_SUPPORTED,
                roundTrip(
                                MsgType.FILE_FINISHED,
                                FileFinished.failed(TRANSFER, ErrorCode.NOT_SUPPORTED, "no file roots"),
                                FileFinished.class)
                        .code());
    }

    /**
     * The arithmetic the whole transport choice rests on. A 128 KiB block is 175,100 base64 characters, and
     * the frame it lives in has to stay under the 262,144 character budget — with room, because the frame
     * also carries the index and the digest. If anyone raises {@code FileOpen.MAX_CHUNK_BYTES} past what
     * fits, this fails instead of a transfer failing in the field.
     */
    @Test
    void aFullSizeBlockFitsOneFrameWithRoomToSpare() {
        byte[] block = new byte[FileOpen.MAX_CHUNK_BYTES];
        FileChunk chunk = new FileChunk(TRANSFER, 320, FileChunk.digestOf(block), Base64Bytes.of(block));
        String frame = codec.encode(ProtocolVersion.CURRENT, MsgType.FILE_CHUNK, 1, NOW, chunk);

        assertTrue(
                frame.length() < FrameCodec.MAX_FRAME_CHARS,
                "a maximal chunk is " + frame.length() + " characters of a " + FrameCodec.MAX_FRAME_CHARS
                        + " character frame");
        assertTrue(
                FrameCodec.MAX_FRAME_CHARS - frame.length() > 1_024,
                "and it leaves headroom rather than one spare character");
    }

    /**
     * The other half of that arithmetic: a chunk is bounded by the block size, an acknowledgement is bounded
     * only by how many numbers it names. A new file asks for every block index the receiver still needs, so
     * the frame grows with the file and shrinks with the block size — and this is the first time that ceiling
     * is pinned by an assertion instead of by prose in a javadoc.
     *
     * <p>Measured by encoding rather than by counting on paper, because the fixed part of the frame is not
     * free: the sequence number alone is worth up to eighteen characters between a fresh session and an old
     * one, and a limit balanced on the crossing would move with it.
     */
    @Test
    void theWidestAnswerAReceiverIsAllowedToGiveStillFitsOneFrame() {
        String widest = acknowledge(Long.MAX_VALUE, FileOpenAck.MAX_MISSING_BLOCKS);
        assertTrue(
                widest.length() < FrameCodec.MAX_FRAME_CHARS,
                "the widest permitted acknowledgement is " + widest.length() + " characters of a "
                        + FrameCodec.MAX_FRAME_CHARS + " character frame");

        int crossing = firstAckThatDoesNotFit();
        System.out.println("[frame-ack] widest permitted ack = " + widest.length() + " chars of "
                + FrameCodec.MAX_FRAME_CHARS + ", crossing at " + crossing + " blocks");
        assertTrue(
                crossing > FileOpenAck.MAX_MISSING_BLOCKS,
                "the frame budget runs out at " + crossing + " blocks, so the protocol's limit of "
                        + FileOpenAck.MAX_MISSING_BLOCKS + " refuses nothing it could have carried");
        assertTrue(
                crossing - FileOpenAck.MAX_MISSING_BLOCKS < 1_000,
                "and it is a limit, not a guess: the crossing is only " + (crossing - FileOpenAck.MAX_MISSING_BLOCKS)
                        + " blocks away from it");
    }

    /**
     * The crossing has to be found on the far side of the limit, where the record itself refuses to be built
     * — so the measurement is made on a shape with the same field names and no guard, and that equivalence is
     * asserted rather than assumed: below the limit the two encodings are the same characters.
     */
    private record UnboundedAck(String transferId, List<Integer> missingBlocks) {}

    private String acknowledge(long sequence, int blocks) {
        List<Integer> indexes = IntStream.range(0, blocks).boxed().toList();
        String wide = codec.encode(
                ProtocolVersion.CURRENT, MsgType.FILE_OPEN_ACK, sequence, NOW, new UnboundedAck(TRANSFER, indexes));
        if (blocks <= FileOpenAck.MAX_MISSING_BLOCKS) {
            assertEquals(
                    codec.encode(
                            ProtocolVersion.CURRENT,
                            MsgType.FILE_OPEN_ACK,
                            sequence,
                            NOW,
                            new FileOpenAck(TRANSFER, indexes)),
                    wide,
                    "the shape being measured past the limit is the record itself below it");
        }
        return wide;
    }

    /**
     * The first block count whose acknowledgement the encoder will not produce whole, found by encoding
     * rather than by arithmetic on paper.
     */
    private int firstAckThatDoesNotFit() {
        int low = 1;
        int high = 2 * FileOpenAck.MAX_MISSING_BLOCKS;
        while (low < high) {
            int middle = low + (high - low + 1) / 2;
            if (acknowledge(Long.MAX_VALUE, middle).length() <= FrameCodec.MAX_FRAME_CHARS) {
                low = middle;
            } else {
                high = middle - 1;
            }
        }
        return low + 1;
    }

    @Test
    void aChunkLargerThanTheContractAllowsNeverReachesTheCodec() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new FileOpen(
                        TRANSFER,
                        FileDirection.PUSH,
                        "apps",
                        "apps/new.jar",
                        1_000,
                        OpaqueBytes.of(new byte[32]),
                        FileOpen.MAX_CHUNK_BYTES + 1,
                        false,
                        NOW.plusSeconds(60)));
    }

    @Test
    void aFileFrameAnOldPeerHasNeverSeenIsRejectedWithoutKillingTheSession() {
        // The control plane turns an unknown code into InvalidFrameException, which is what lets it answer
        // ERROR and keep reading; a new frame must never be a reason to drop the connection.
        String future = "{\"major\":1,\"minor\":1,\"type\":99,\"seq\":1,\"issuedAt\":1762000000}";

        assertThrows(InvalidFrameException.class, () -> codec.decode(future));
    }

    private <T> T roundTrip(MsgType type, T body, Class<T> target) {
        String frame = codec.encode(ProtocolVersion.CURRENT, type, 7, NOW, body);
        return codec.body(codec.decode(frame), target);
    }
}
