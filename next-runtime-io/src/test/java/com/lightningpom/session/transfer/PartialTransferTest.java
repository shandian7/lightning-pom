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
package com.lightningpom.session.transfer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.protocol.FileChunk;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Receiving a file in blocks: what may be published, what must be thrown away, and what has to survive the
 * process so that a resume is a fact about the disk rather than a promise about memory.
 */
class PartialTransferTest {

    /** The smallest block size a receiver accepts; the shapes below are built at exactly this geometry. */
    private static final int CHUNK = PartialTransfer.MIN_CHUNK_BYTES;
    /** Five blocks: the multi-block shape the offset, bitmap and resume assertions need. */
    private static final byte[] EVEN = pattern(5 * CHUNK);
    /** Three whole blocks and a short tail: the shape that proves only the last block may be short. */
    private static final byte[] ODD = pattern(3 * CHUNK + 100);

    @TempDir
    Path dir;

    private Path workspace;
    private Path target;

    @BeforeEach
    void prepare() throws IOException {
        workspace = dir.resolve("workspace");
        target = dir.resolve("exposed").resolve("app.jar");
        Files.createDirectories(target.getParent());
    }

    @Test
    void blocksLandAtTheOffsetTheirIndexImpliesWhateverOrderTheyArrive() throws IOException {
        try (PartialTransfer transfer = start("1111-1111", EVEN, DIGEST_OF_EVEN)) {
            assertEquals(5, transfer.blockCount());
            for (int index : List.of(4, 0, 3, 1, 2)) {
                write(transfer, index, EVEN);
            }
            assertEquals(List.of(), transfer.missingBlocks());
            transfer.publish();
        }

        assertArrayEquals(EVEN, Files.readAllBytes(target));
        assertFalse(Files.exists(workspace.resolve("1111-1111.partial")), "published means the partial is gone");
        assertFalse(Files.exists(workspace.resolve("1111-1111.meta")), "and so is its sidecar");
    }

    @Test
    void theFinalBlockMayBeShortAndAnyOtherBlockMayNot() throws IOException {
        try (PartialTransfer transfer = start("1111-1111", ODD, DIGEST_OF_ODD)) {
            assertEquals(4, transfer.blockCount());
            byte[] oversized = new byte[CHUNK + 1];
            assertThrows(
                    FileRejectedException.class, () -> transfer.writeBlock(0, oversized, ContentDigest.hex(oversized)));
            assertThrows(
                    FileRejectedException.class,
                    () -> transfer.writeBlock(1, new byte[4], ContentDigest.hex(new byte[4])),
                    "only the tail may be shorter than the chunk");

            for (int index = 0; index < transfer.blockCount(); index++) {
                write(transfer, index, ODD);
            }
            transfer.publish();
        }
        assertArrayEquals(ODD, Files.readAllBytes(target));
    }

    @Test
    void aRetransmittedBlockRewritesTheSameBytesRatherThanAppending() throws IOException {
        try (PartialTransfer transfer = start("1111-1111", EVEN, DIGEST_OF_EVEN)) {
            write(transfer, 0, EVEN);
            write(transfer, 0, EVEN);
            for (int index = 1; index < transfer.blockCount(); index++) {
                write(transfer, index, EVEN);
            }
            transfer.publish();
        }
        assertArrayEquals(EVEN, Files.readAllBytes(target));
    }

    @Test
    void aBlockThatDoesNotMatchItsOwnDigestIsRefusedAndNotRecorded() throws IOException {
        try (PartialTransfer transfer = start("1111-1111", EVEN, DIGEST_OF_EVEN)) {
            byte[] tampered = slice(1, EVEN).clone();
            tampered[0] ^= 0xFF;

            assertThrows(
                    FileRejectedException.class,
                    () -> transfer.writeBlock(1, tampered, ContentDigest.hex(slice(1, EVEN))));
            assertFalse(transfer.hasBlock(1), "a refused block must not count as received");
            assertTrue(transfer.missingBlocks().contains(1));
        }
    }

    @Test
    void publishingRefusesWhileBlocksAreMissingAndKeepsThePartialForTheRetry() throws IOException {
        PartialTransfer transfer = start("1111-1111", EVEN, DIGEST_OF_EVEN);
        write(transfer, 0, EVEN);
        transfer.close();

        try (PartialTransfer reopened = resume("1111-1111", EVEN, DIGEST_OF_EVEN)) {
            FileRejectedException failure = assertThrows(FileRejectedException.class, reopened::publish);
            assertTrue(failure.getMessage().contains("missing"), failure.getMessage());
        }
        assertTrue(Files.exists(workspace.resolve("1111-1111.partial")), "the received blocks are still there");
        assertFalse(Files.exists(target), "and nothing reached the target");
    }

    /**
     * The behaviour the old merge got backwards: it wrote the result first and asserted the digest
     * afterwards, so a corrupt file replaced a good one. Here the partial is deleted and the target is
     * exactly what it was.
     */
    @Test
    void aFileWhoseDigestDoesNotMatchIsDeletedInsteadOfPublished() throws IOException {
        Files.writeString(target, "the previous good content");

        try (PartialTransfer transfer =
                start("1111-1111", EVEN, ContentDigest.hex("different content".getBytes(StandardCharsets.UTF_8)))) {
            for (int index = 0; index < transfer.blockCount(); index++) {
                write(transfer, index, EVEN);
            }
            FileRejectedException failure = assertThrows(FileRejectedException.class, transfer::publish);
            assertTrue(failure.getMessage().contains("deleted"), failure.getMessage());
        }

        assertEquals("the previous good content", Files.readString(target));
        assertFalse(Files.exists(workspace.resolve("1111-1111.partial")));
        assertFalse(Files.exists(workspace.resolve("1111-1111.meta")));
    }

    @Test
    void anExistingTargetIsOnlyReplacedWhenTheTransferWasAllowedTo() throws IOException {
        Files.writeString(target, "old");

        try (PartialTransfer refused = start("1111-1111", EVEN, DIGEST_OF_EVEN)) {
            writeAll(refused, EVEN);
            assertThrows(FileRejectedException.class, refused::publish);
        }
        assertEquals("old", Files.readString(target));

        try (PartialTransfer allowed = PartialTransfer.start(
                workspace, "2222-2222", target, EVEN.length, DIGEST_OF_EVEN, CHUNK, expiry(), true)) {
            writeAll(allowed, EVEN);
            allowed.publish();
        }
        assertArrayEquals(EVEN, Files.readAllBytes(target));
    }

    /**
     * Resume is only defined for the same file. The id alone proves nothing: splicing a new file onto an old
     * bitmap produces content that matches no digest anybody agreed to.
     */
    @Test
    void resumingIsRefusedWhenTheParametersDiffer() throws IOException {
        try (PartialTransfer transfer = start("1111-1111", EVEN, DIGEST_OF_EVEN)) {
            write(transfer, 0, EVEN);
        }

        assertThrows(FileRejectedException.class, () -> resume("1111-1111", EVEN, DIGEST_OF_ODD));
        assertThrows(FileRejectedException.class, () -> resume("1111-1111", ODD, DIGEST_OF_EVEN));
        assertThrows(
                FileRejectedException.class,
                () -> PartialTransfer.resume(
                        workspace, "t-9", target, EVEN.length, DIGEST_OF_EVEN, CHUNK, expiry(), false));
    }

    @Test
    void theReceivedBitmapSurvivesACloseAndReopen() throws IOException {
        try (PartialTransfer transfer = start("1111-1111", EVEN, DIGEST_OF_EVEN)) {
            write(transfer, 0, EVEN);
            write(transfer, 2, EVEN);
        }

        try (PartialTransfer reopened = resume("1111-1111", EVEN, DIGEST_OF_EVEN)) {
            assertEquals(
                    List.of(1, 3, 4),
                    reopened.missingBlocks(),
                    "the sidecar is the truth about which blocks are already on disk");
            writeAll(reopened, EVEN);
            reopened.publish();
        }
        assertArrayEquals(EVEN, Files.readAllBytes(target));
    }

    @Test
    void cancellingRemovesThePartialAndItsSidecar() throws IOException {
        PartialTransfer transfer = start("1111-1111", EVEN, DIGEST_OF_EVEN);
        write(transfer, 0, EVEN);
        transfer.abort();

        assertFalse(Files.exists(workspace.resolve("1111-1111.partial")));
        assertFalse(Files.exists(workspace.resolve("1111-1111.meta")));
    }

    /**
     * Expiry is the peer's own promise, and the collector takes a clock so this is testable without waiting:
     * one transfer due in a minute, one due tomorrow, and the janitor runs two hours from now.
     */
    @Test
    void expiredTransfersAreCollectedAndLiveOnesAreLeftAlone() throws IOException {
        PartialTransfer soon = PartialTransfer.start(
                workspace,
                "1111-1111",
                target,
                EVEN.length,
                DIGEST_OF_EVEN,
                CHUNK,
                Instant.now().plus(1, ChronoUnit.MINUTES),
                false);
        soon.close();
        PartialTransfer later = PartialTransfer.start(
                workspace,
                "2222-2222",
                target,
                EVEN.length,
                DIGEST_OF_EVEN,
                CHUNK,
                Instant.now().plus(1, ChronoUnit.DAYS),
                false);
        later.close();

        assertEquals(1, PartialTransfer.collect(workspace, Instant.now().plus(2, ChronoUnit.HOURS), Set.of()));
        assertFalse(Files.exists(workspace.resolve("1111-1111.partial")), "the expired one is gone");
        assertFalse(Files.exists(workspace.resolve("1111-1111.meta")), "and its sidecar with it");
        assertTrue(Files.exists(workspace.resolve("2222-2222.partial")), "the live one is untouched");
    }

    @Test
    void aTransferCannotBeStartedWithAnExpiryThatHasAlreadyPassed() {
        assertThrows(
                FileRejectedException.class,
                () -> PartialTransfer.start(
                        workspace,
                        "1111-1111",
                        target,
                        EVEN.length,
                        DIGEST_OF_EVEN,
                        CHUNK,
                        Instant.now().minus(1, ChronoUnit.HOURS),
                        false));
    }

    @Test
    void aSidecarThatCannotBeReadIsLeftForAHumanRatherThanDeletedOnAHunch() throws IOException {
        Files.createDirectories(workspace);
        Files.writeString(workspace.resolve("junk.meta"), "not a lightningpom-partial-1 record");

        assertEquals(0, PartialTransfer.collect(workspace, Instant.now().plusSeconds(3600), Set.of()));
        assertTrue(Files.exists(workspace.resolve("junk.meta")));
    }

    /**
     * A kill between opening the partial and renaming the first sidecar leaves a partial nothing can use:
     * resume refuses without a sidecar, and start refuses while the partial exists, so its id is blocked for
     * good. The collector takes it once it is clearly not a start() sitting between two syscalls right now.
     */
    @Test
    void aPartialWhoseSidecarNeverLandedIsCollectedAfterTheGraceAndLeftAloneBeforeIt() throws IOException {
        Files.createDirectories(workspace);
        Path partial = Files.write(workspace.resolve("3333-3333.partial"), new byte[] {1, 2, 3});

        assertEquals(
                0,
                PartialTransfer.collect(workspace, Instant.now(), Set.of()),
                "a partial this fresh may belong to a start() that has not written its sidecar yet");
        assertTrue(Files.exists(partial));

        assertEquals(
                1,
                PartialTransfer.collect(
                        workspace,
                        Instant.now().plus(PartialTransfer.ORPHAN_GRACE).plusSeconds(1),
                        Set.of()));
        assertFalse(Files.exists(partial), "past the grace it is a crash leftover, and it can never be resumed");
    }

    /**
     * The reader the spool reconciler uses: it reports ids whose own deadline passed and deletes
     * nothing, because closing the ledger row and taking the files are two different steps.
     */
    @Test
    void expiredIdsAreReportedWithoutDeletingAnything() throws IOException {
        PartialTransfer.start(
                        workspace,
                        "9999-9999",
                        target,
                        EVEN.length,
                        DIGEST_OF_EVEN,
                        CHUNK,
                        Instant.now().plus(1, ChronoUnit.MINUTES),
                        false)
                .close();
        PartialTransfer.start(
                        workspace,
                        "aaaa-aaaa",
                        target,
                        EVEN.length,
                        DIGEST_OF_EVEN,
                        CHUNK,
                        Instant.now().plus(1, ChronoUnit.DAYS),
                        false)
                .close();
        Files.writeString(workspace.resolve("junk.meta"), "not a lightningpom-partial-1 record");

        Set<String> expired =
                PartialTransfer.expiredTransferIds(workspace, Instant.now().plus(2, ChronoUnit.HOURS));

        assertEquals(Set.of("9999-9999"), expired);
        assertTrue(Files.exists(workspace.resolve("9999-9999.partial")), "the reader reports, it does not delete");
        assertTrue(Files.exists(workspace.resolve("junk.meta")), "an unreadable sidecar is not evidence");
    }

    @Test
    void expiredIdsOnAWorkspaceThatIsNotThereAreEmpty() {
        assertTrue(PartialTransfer.expiredTransferIds(dir.resolve("no-such-workspace"), Instant.now())
                .isEmpty());
    }

    @Test
    void aSidecarTempWhoseTransferNeverStartedIsCollectedAfterTheGrace() throws IOException {
        Files.createDirectories(workspace);
        Path temp = Files.createFile(workspace.resolve("4444-4444.meta.writing"));

        assertEquals(0, PartialTransfer.collect(workspace, Instant.now(), Set.of()));
        assertTrue(Files.exists(temp));

        assertEquals(
                1,
                PartialTransfer.collect(
                        workspace,
                        Instant.now().plus(PartialTransfer.ORPHAN_GRACE).plusSeconds(1),
                        Set.of()));
        assertFalse(Files.exists(temp));
    }

    @Test
    void aSidecarTempBesideALiveSidecarIsLeftAlone() throws IOException {
        PartialTransfer.start(
                        workspace,
                        "5555-5555",
                        target,
                        EVEN.length,
                        DIGEST_OF_EVEN,
                        CHUNK,
                        Instant.now().plus(1, ChronoUnit.DAYS),
                        false)
                .close();
        Path temp = Files.createFile(workspace.resolve("5555-5555.meta.writing"));

        assertEquals(
                0,
                PartialTransfer.collect(
                        workspace,
                        Instant.now().plus(PartialTransfer.ORPHAN_GRACE).plusSeconds(1),
                        Set.of()),
                "the sidecar's own deadline is tomorrow, so neither it nor its temp is due");
        assertTrue(Files.exists(temp));
        assertTrue(Files.exists(workspace.resolve("5555-5555.partial")));
    }

    @Test
    void collectingAnExpiredTransferTakesItsSidecarTempWithIt() throws IOException {
        PartialTransfer.start(
                        workspace,
                        "6666-6666",
                        target,
                        EVEN.length,
                        DIGEST_OF_EVEN,
                        CHUNK,
                        Instant.now().plus(1, ChronoUnit.MINUTES),
                        false)
                .close();
        Path temp = Files.createFile(workspace.resolve("6666-6666.meta.writing"));

        assertEquals(1, PartialTransfer.collect(workspace, Instant.now().plus(2, ChronoUnit.HOURS), Set.of()));
        assertFalse(Files.exists(temp), "the temp of a collected transfer is not a second kind of leftover");
    }

    @Test
    void anIdThatIsKeptIsLeftAloneEvenWithoutASidecar() throws IOException {
        Files.createDirectories(workspace);
        Path partial = Files.write(workspace.resolve("7777-7777.partial"), new byte[] {1});

        assertEquals(
                0, PartialTransfer.collect(workspace, Instant.now().plus(1, ChronoUnit.DAYS), Set.of("7777-7777")));
        assertTrue(Files.exists(partial));
    }

    @Test
    void collectingACrashLeftoverReleasesItsId() throws IOException {
        Files.createDirectories(workspace);
        Files.write(workspace.resolve("8888-8888.partial"), new byte[] {1});
        assertThrows(
                FileRejectedException.class,
                () -> start("8888-8888", EVEN, DIGEST_OF_EVEN),
                "a leftover partial blocks every later transfer with the same id");

        PartialTransfer.collect(
                workspace, Instant.now().plus(PartialTransfer.ORPHAN_GRACE).plusSeconds(1), Set.of());
        try (PartialTransfer reopened = start("8888-8888", EVEN, DIGEST_OF_EVEN)) {
            assertEquals(5, reopened.blockCount());
        }
    }

    @Test
    void aPartialBesideAnUnreadableSidecarIsStillLeftForAHuman() throws IOException {
        Files.createDirectories(workspace);
        Files.writeString(workspace.resolve("junk.meta"), "not a lightningpom-partial-1 record");
        Path partial = Files.write(workspace.resolve("junk.partial"), new byte[] {1});

        assertEquals(0, PartialTransfer.collect(workspace, Instant.now().plus(365, ChronoUnit.DAYS), Set.of()));
        assertTrue(Files.exists(partial), "an unreadable sidecar may still describe work somebody can look at");
        assertTrue(Files.exists(workspace.resolve("junk.meta")));
    }

    @Test
    void startingTwiceWithTheSameIdIsRefused() throws IOException {
        try (PartialTransfer first = start("1111-1111", EVEN, DIGEST_OF_EVEN)) {
            assertThrows(FileRejectedException.class, () -> start("1111-1111", EVEN, DIGEST_OF_EVEN));
        }
    }

    @Test
    void anIdThatCouldBecomeAPathIsRefused() {
        assertThrows(FileRejectedException.class, () -> start("../escape", EVEN, DIGEST_OF_EVEN));
        assertThrows(FileRejectedException.class, () -> start("a b", EVEN, DIGEST_OF_EVEN));
        assertThrows(FileRejectedException.class, () -> start("", EVEN, DIGEST_OF_EVEN));
    }

    @Test
    void aDigestThatIsNotSixtyFourHexCharsIsRefusedBeforeAnythingIsWritten() {
        assertThrows(
                FileRejectedException.class,
                () -> PartialTransfer.start(
                        workspace, "1111-1111", target, EVEN.length, "not-a-digest", CHUNK, expiry(), false));
        assertThrows(
                FileRejectedException.class,
                () -> PartialTransfer.start(workspace, "1111-1111", target, 0, DIGEST_OF_EVEN, CHUNK, expiry(), false));
        assertFalse(Files.exists(workspace.resolve("1111-1111.partial")), "a refused start leaves no partial behind");
    }

    /**
     * A publish is a rename, and a rename across volumes is not a rename: Windows says so, while a machine
     * with one filesystem lets every test pass. The answer has to be a refusal that names the reason — an
     * unmapped IOException would reach the caller as "the agent lost the session", sending an operator after
     * a network when their own mount layout is the problem.
     */
    @Test
    void aPublishAcrossVolumesIsRefusedWithItsReason() throws IOException {
        Path distantDir = firstWritableDirectoryOnAnotherVolume(workspace);
        Assumptions.assumeTrue(
                distantDir != null,
                "this machine exposes one writable volume, so a cross-volume rename cannot be built here");
        try {
            Path distant = distantDir.resolve("published.bin");
            try (PartialTransfer transfer = PartialTransfer.start(
                    workspace, "1111-1111", distant, EVEN.length, DIGEST_OF_EVEN, CHUNK, expiry(), false)) {
                writeAll(transfer, EVEN);

                FileRejectedException refused = assertThrows(FileRejectedException.class, transfer::publish);
                assertTrue(refused.getMessage().contains("one volume"), refused.getMessage());
                assertFalse(Files.exists(distant), "a refused publish leaves nothing at the target");
            }
        } finally {
            Files.deleteIfExists(distantDir);
        }
    }

    private static Path firstWritableDirectoryOnAnotherVolume(Path from) {
        Path home = from.toAbsolutePath().getRoot();
        FileStore homeStore;
        try {
            homeStore = Files.getFileStore(home);
        } catch (IOException _) {
            return null;
        }
        for (File candidate : File.listRoots()) {
            Path root = candidate.toPath();
            if (root.equals(home)) {
                continue;
            }
            try {
                if (Files.getFileStore(root).equals(homeStore)) {
                    continue;
                }
                return Files.createTempDirectory(root, "lightningpom-cross-volume");
            } catch (IOException | SecurityException _) {
                // An empty card slot or a protected drive is not a candidate, and not a failure either.
            }
        }
        return null;
    }

    private static final String DIGEST_OF_EVEN = ContentDigest.hex(EVEN);
    private static final String DIGEST_OF_ODD = ContentDigest.hex(ODD);

    /**
     * The agent computes a block digest one way and the wire carries it from another module. If those two
     * ever disagreed, every block would be refused as tampered and the failure would look like a broken
     * network — so they are pinned to the same function of the same bytes here.
     */
    @Test
    void theDigestTheAgentComputesIsTheDigestTheWireCarries() {
        byte[] block = slice(0, EVEN);

        assertEquals(FileChunk.digestOf(block).toHex(), ContentDigest.hex(block));
    }

    /**
     * A 1-byte block is legal on the wire so old peers still parse, but a receiver that built a partial at that
     * geometry would spend the whole transfer on acknowledgements and bitmap writes. The floor is enforced
     * before the partial exists, so a refusal leaves nothing to collect.
     */
    @Test
    void aBlockSizeBelowTheReceiversFloorIsRefusedBeforeAnythingIsWritten() throws IOException {
        FileRejectedException refused = assertThrows(
                FileRejectedException.class,
                () -> PartialTransfer.start(
                        workspace,
                        "1111-1111",
                        target,
                        EVEN.length,
                        DIGEST_OF_EVEN,
                        PartialTransfer.MIN_CHUNK_BYTES - 1,
                        expiry(),
                        false));
        assertTrue(
                refused.getMessage().contains(Integer.toString(PartialTransfer.MIN_CHUNK_BYTES)), refused.getMessage());
        assertFalse(
                Files.exists(workspace.resolve("1111-1111.partial")),
                "a geometry the receiver refuses must not leave a partial to collect");

        try (PartialTransfer accepted = PartialTransfer.start(
                workspace,
                "1111-1111",
                target,
                EVEN.length,
                DIGEST_OF_EVEN,
                PartialTransfer.MIN_CHUNK_BYTES,
                expiry(),
                false)) {
            assertEquals(5, accepted.blockCount(), "the floor itself is a legal geometry");
        }
    }

    /**
     * The sidecar is a checkpoint, not a journal. Rewriting the whole bitmap after every block is quadratic in
     * the block count, so only every {@link PartialTransfer#SIDECAR_CHECKPOINT_BLOCKS}th block and the last one
     * may write it; a crash then costs at most the blocks since the last checkpoint, which a resume asks for
     * anyway.
     */
    @Test
    void theSidecarIsCheckpointedRatherThanWrittenAfterEveryBlock() throws IOException {
        int blocks = PartialTransfer.SIDECAR_CHECKPOINT_BLOCKS + 44;
        byte[] large = pattern(CHUNK * blocks);
        String digest = ContentDigest.hex(large);

        try (PartialTransfer transfer =
                PartialTransfer.start(workspace, "7777-7777", target, large.length, digest, CHUNK, expiry(), false)) {
            assertEquals(blocks, transfer.blockCount());
            assertEquals(1, transfer.sidecarWriteCount(), "start records the empty bitmap once");
            write(transfer, 0, large);
            assertEquals(2, transfer.sidecarWriteCount(), "block 0 is the first checkpoint");
            for (int index = 1; index < PartialTransfer.SIDECAR_CHECKPOINT_BLOCKS; index++) {
                write(transfer, index, large);
            }
            assertEquals(
                    2,
                    transfer.sidecarWriteCount(),
                    "the blocks between checkpoints must not rewrite the whole bitmap");

            write(transfer, PartialTransfer.SIDECAR_CHECKPOINT_BLOCKS, large);
            assertEquals(3, transfer.sidecarWriteCount(), "every 256th block is a checkpoint");
            for (int index = PartialTransfer.SIDECAR_CHECKPOINT_BLOCKS + 1; index < blocks - 1; index++) {
                write(transfer, index, large);
            }
            assertEquals(3, transfer.sidecarWriteCount(), "and the blocks after it are not");

            write(transfer, blocks - 1, large);
            assertEquals(
                    4,
                    transfer.sidecarWriteCount(),
                    "the last block always checkpoints, so a complete file is always resumable");
            transfer.publish();
            assertEquals(5, transfer.sidecarWriteCount(), "publish checkpoints once more before the rename");
        }

        assertArrayEquals(large, Files.readAllBytes(target));
    }

    private static void writeAll(PartialTransfer transfer, byte[] content) throws IOException {
        for (int index = 0; index < transfer.blockCount(); index++) {
            write(transfer, index, content);
        }
    }

    private static void write(PartialTransfer transfer, int index, byte[] content) throws IOException {
        byte[] block = slice(index, content);
        transfer.writeBlock(index, block, ContentDigest.hex(block));
    }

    private static byte[] slice(int index, byte[] content) {
        int from = index * CHUNK;
        if (from >= content.length) {
            throw new IllegalArgumentException("block " + index + " is past the end of " + content.length + " bytes");
        }
        return Arrays.copyOfRange(content, from, Math.min(from + CHUNK, content.length));
    }

    private static byte[] pattern(int length) {
        byte[] content = new byte[length];
        for (int index = 0; index < length; index++) {
            content[index] = (byte) ('a' + index % 26);
        }
        return content;
    }

    /**
     * A resume used to take the caller's expiresAt and replaceExisting at face value. Both arrive from the
     * peer, so re-presenting them could keep a half file alive forever or turn a create-only transfer into
     * one that overwrites its target. The sidecar written at start is the only authority on those two terms.
     */
    @Test
    void aResumeKeepsTheSidecarDeadlineAndReplaceFlagInsteadOfTrustingThePeer() throws IOException {
        Instant originalExpiry = Instant.now().plusSeconds(30).truncatedTo(ChronoUnit.SECONDS);
        try (PartialTransfer first = PartialTransfer.start(
                workspace, "2222-2222", target, EVEN.length, DIGEST_OF_EVEN, CHUNK, originalExpiry, false)) {
            write(first, 0, EVEN);
        }

        try (PartialTransfer reopened = PartialTransfer.resume(
                workspace,
                "2222-2222",
                target,
                EVEN.length,
                DIGEST_OF_EVEN,
                CHUNK,
                Instant.now().plus(1, ChronoUnit.DAYS),
                true)) {
            write(reopened, 1, EVEN);
        }

        List<String> sidecar = Files.readAllLines(workspace.resolve("2222-2222.meta"));
        assertEquals(
                Long.toString(originalExpiry.getEpochSecond()),
                sidecar.get(6),
                "the deadline is the one the transfer started with, not the one the peer just asked for");
        assertEquals("false", sidecar.get(7), "a resume may not escalate to overwriting the target");
    }

    private static Instant expiry() {
        return Instant.now().plus(1, ChronoUnit.HOURS);
    }

    private PartialTransfer start(String id, byte[] content, String digest) throws IOException {
        return PartialTransfer.start(workspace, id, target, content.length, digest, CHUNK, expiry(), false);
    }

    private PartialTransfer resume(String id, byte[] content, String digest) throws IOException {
        return PartialTransfer.resume(workspace, id, target, content.length, digest, CHUNK, expiry(), false);
    }
}
