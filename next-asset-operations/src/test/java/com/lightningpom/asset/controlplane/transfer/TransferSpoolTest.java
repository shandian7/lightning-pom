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
package com.lightningpom.asset.controlplane.transfer;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.asset.core.transfer.SpoolLeftovers;
import com.lightningpom.session.transfer.ContentDigest;
import com.lightningpom.session.transfer.PartialTransfer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The control plane's own disk, measured against the two ways an upload can be wrong: too big, and empty.
 * Both are checked while the bytes are being copied, because the size a client claims is a claim.
 */
class TransferSpoolTest {

    private static final byte[] CONTENT = "lightningpom upload spool".repeat(64).getBytes(StandardCharsets.UTF_8);

    /** The smallest block a receiver accepts (PartialTransfer's floor); these fixtures only need a sidecar. */
    private static final int CHUNK = 4096;

    @Test
    void anUploadLandsAsAFileSomebodyElseCanMeasure(@TempDir Path directory) throws IOException {
        TransferSpool spool = new TransferSpool(directory, 1_000_000);

        TransferSpool.Spooled landed = spool.receive(new ByteArrayInputStream(CONTENT));

        assertEquals(CONTENT.length, landed.sizeBytes());
        assertEquals(CONTENT.length, Files.size(landed.file()));
        assertTrue(
                landed.file().startsWith(directory.resolve("uploads")),
                landed.file().toString());
        assertArrayEqual(CONTENT, Files.readAllBytes(landed.file()));
    }

    /**
     * The spool's digest is what a push declares and what the receiver verifies the assembled file against,
     * so a digest that is merely self-consistent would be invisible here and fatal there: it has to be the
     * SHA-256 of the bytes, computed the same way anybody else would compute it.
     */
    @Test
    void theDigestTheSpoolReportsIsTheFilesOwnSha256(@TempDir Path directory) throws Exception {
        TransferSpool.Spooled landed =
                new TransferSpool(directory, 1_000_000).receive(new ByteArrayInputStream(CONTENT));

        assertEquals(
                HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(CONTENT)),
                landed.sha256().toHex());
        assertEquals(32, landed.sha256().length());
    }

    @Test
    void bytesPastTheCeilingAreRefusedAndNothingIsLeftOnDisk(@TempDir Path directory) throws IOException {
        TransferSpool spool = new TransferSpool(directory, CONTENT.length / 2);

        assertThrows(UploadTooLargeException.class, () -> spool.receive(new ByteArrayInputStream(CONTENT)));

        try (var leftovers = Files.list(directory.resolve("uploads"))) {
            assertEquals(0, leftovers.count(), "a refused upload must not become an orphan in the spool");
        }
    }

    /**
     * The ceiling has to stop the copy, not finish it. A reader that swallowed the whole stream before
     * complaining would let a client fill a socket and this process's patience with one oversized part, which
     * is the exact shape of the old project's "upload the whole thing into memory, then check".
     */
    @Test
    void aCeilingBreachStopsReadingInsteadOfFinishingTheStream(@TempDir Path directory) {
        List<Integer> readSizes = new ArrayList<>();
        InputStream endless = new InputStream() {
            private long remaining = 4_000_000;

            @Override
            public int read(byte[] buffer) {
                if (remaining <= 0) {
                    return -1;
                }
                int taken = (int) Math.min(buffer.length, remaining);
                remaining -= taken;
                readSizes.add(taken);
                return taken;
            }

            @Override
            public int read() {
                // Loud on purpose: the spool is supposed to copy in buffers, and a single-byte read here
                // would be one byte per syscall on the way to whatever it was reading.
                throw new UnsupportedOperationException("the spool reads in buffers");
            }
        };

        TransferSpool spool = new TransferSpool(directory, 20_000);
        assertThrows(UploadTooLargeException.class, () -> spool.receive(endless));
        assertTrue(readSizes.size() <= 4, "read " + readSizes.size() + " buffers past a 20 KB ceiling");
    }

    @Test
    void anEmptyPartIsRefusedAsABadRequestAndLeavesNoFile(@TempDir Path directory) throws IOException {
        TransferSpool spool = new TransferSpool(directory, 1_000);

        assertThrows(IllegalArgumentException.class, () -> spool.receive(new ByteArrayInputStream(new byte[0])));

        try (var leftovers = Files.list(directory.resolve("uploads"))) {
            assertEquals(0, leftovers.count());
        }
    }

    @Test
    void aPullGetsATargetWhoseDirectoryAlreadyExists(@TempDir Path directory) {
        TransferSpool spool = new TransferSpool(directory, 1_000);
        String transferId = "0b9a0d3f-1c2e-4a5b-8d7c-6e5f4a3b2c1d";

        Path target = spool.allocateDownload(transferId);

        assertEquals(transferId, target.getFileName().toString());
        assertTrue(Files.isDirectory(target.getParent()), "publishing is a rename, so the parent must exist");
    }

    /**
     * A transfer id is used as a file name here. The alphabet is the one the receiving spool already holds it
     * to, and the refusal is about the shape rather than about whether the directory would have been escaped.
     */
    @Test
    void aNameThatCouldBecomeAPathIsNotATransferId(@TempDir Path directory) {
        TransferSpool spool = new TransferSpool(directory, 1_000);

        for (String hostile : List.of("../../evil", "a/b", "", "name with space", "x".repeat(65))) {
            assertThrows(IllegalArgumentException.class, () -> spool.allocateDownload(hostile), hostile);
        }
    }

    @Test
    void discardIsQuietWhenTheFileIsAlreadyGone(@TempDir Path directory) {
        new TransferSpool(directory, 1_000).discard(directory.resolve("never-existed"));
    }

    @Test
    void aCeilingOfZeroWouldRefuseEveryUpload(@TempDir Path directory) {
        assertThrows(IllegalArgumentException.class, () -> new TransferSpool(directory, 0));
    }

    /**
     * The failure this exists for: a download interrupted by a dying process leaves a half-file and the sidecar
     * that describes it, and nothing else in the deployment ever visits that directory again. The deadline the
     * spool wrote for itself is what makes the leftovers collectable — not a guess about how long a download
     * should have taken.
     */
    @Test
    void anExpiredHalfDownloadIsTakenBackTogetherWithItsSidecar(@TempDir Path directory) throws Exception {
        TransferSpool spool = new TransferSpool(directory, 1_000_000);
        String id = "a1e5-0000";
        // Started inside its own deadline, because a partial nobody intended to finish is not what leaks here:
        // the test asks what happens once the promise the spool wrote has actually run out.
        PartialTransfer.start(
                        directory,
                        id,
                        directory.resolve("pulls").resolve(id),
                        32,
                        "b".repeat(64),
                        CHUNK,
                        Instant.now().plusSeconds(2),
                        true)
                .close();
        assertTrue(Files.exists(directory.resolve(id + ".partial")));

        int collected = spool.discardExpired(Instant.now().plus(Duration.ofMinutes(5)), Duration.ofHours(4));

        assertEquals(1, collected);
        assertTrue(Files.notExists(directory.resolve(id + ".partial")));
        assertTrue(
                Files.notExists(directory.resolve(id + ".meta")),
                "a leftover partial without its sidecar is a file nobody can name");
    }

    @Test
    void aDownloadStillInsideItsOwnDeadlineIsLeftAlone(@TempDir Path directory) throws Exception {
        TransferSpool spool = new TransferSpool(directory, 1_000_000);
        String id = "b2f6-0000";
        PartialTransfer.start(
                        directory,
                        id,
                        directory.resolve("pulls").resolve(id),
                        32,
                        "b".repeat(64),
                        CHUNK,
                        Instant.now().plus(Duration.ofHours(2)),
                        true)
                .close();

        assertEquals(0, spool.discardExpired(Instant.now(), Duration.ofHours(4)));
        assertTrue(
                Files.exists(directory.resolve(id + ".partial")),
                "a transfer still working to its own promise is not somebody else's garbage");
    }

    /**
     * A receiving driver outlives its sidecar's deadline without being gone: the agent has no clock to
     * enforce that deadline, so a slow pull can still be writing blocks. The id is the same {@code keep}
     * the collector documents, and it has to reach the collector or a concurrent pull's sweep deletes the
     * partial under the driver.
     */
    @Test
    void aPartialThisInstanceIsReceivingIsKeptEvenAfterItsOwnDeadline(@TempDir Path directory) throws Exception {
        TransferSpool spool = new TransferSpool(directory, 1_000_000);
        String id = "e5c9-0000";
        PartialTransfer.start(
                        directory,
                        id,
                        directory.resolve("pulls").resolve(id),
                        32,
                        "b".repeat(64),
                        CHUNK,
                        Instant.now().plusSeconds(2),
                        true)
                .close();
        spool.beginReceiving(id);

        assertEquals(
                0,
                spool.discardExpired(Instant.now().plus(Duration.ofMinutes(5)), Duration.ofHours(4)),
                "a partial this instance is writing is not a leftover, whatever its deadline says");
        assertTrue(Files.exists(directory.resolve(id + ".partial")));

        spool.finishReceiving(id);
        assertEquals(
                1,
                spool.discardExpired(Instant.now().plus(Duration.ofMinutes(5)), Duration.ofHours(4)),
                "once the driver is done, the same deadline applies again");
        assertTrue(Files.notExists(directory.resolve(id + ".partial")));
    }

    /**
     * The other leftover: a file that verified, published into {@code pulls/}, and then had nobody left to
     * deliver it. There is no sidecar to ask, so the only evidence is how long the platform has been holding it
     * — and the window is the same one the receiver promised, not a new knob.
     */
    @Test
    void aPublishedFileOlderThanTheWindowIsTakenBackAndAFreshOneIsNot(@TempDir Path directory) throws Exception {
        TransferSpool spool = new TransferSpool(directory, 1_000_000);
        Path pulls = directory.resolve("pulls");
        Files.createDirectories(pulls);
        Path stale = Files.write(pulls.resolve("c3a7-0000"), CONTENT);
        Path recent = Files.write(pulls.resolve("d4b8-0000"), CONTENT);
        Files.setLastModifiedTime(stale, FileTime.from(Instant.now().minus(Duration.ofHours(9))));

        assertEquals(1, spool.discardExpired(Instant.now(), Duration.ofHours(4)));

        assertTrue(Files.notExists(stale));
        assertTrue(Files.exists(recent), "a download that has not been delivered yet is not abandoned yet");
    }

    /**
     * The boundary this design used to carry as a documented risk rather than a fix: a download that moves
     * slower than the whole keep window had its own source taken back <em>while it was being read</em>, and the
     * caller received a truncated body out of a response that had already said how long it was going to be.
     *
     * <p>A write in flight now holds its file, so the sweep passes over it and the bytes still arrive whole —
     * and the hold is released with the write, so the same file becomes an ordinary leftover afterwards.
     */
    @Test
    void aPublishedFileBeingWrittenIntoAResponseSurvivesTheSweepAndArrivesWhole(@TempDir Path directory)
            throws Exception {
        TransferSpool spool = new TransferSpool(directory, 1_000_000);
        Path published = publishAgedFile(spool, directory);
        SlowlyWrittenResponse out = new SlowlyWrittenResponse();

        Thread delivery = Thread.ofVirtual().start(() -> {
            try {
                spool.deliverTo(published, out);
            } catch (IOException failed) {
                out.recordFailure(failed);
            }
        });

        out.awaitFirstByte();
        assertTrue(spool.isBeingDelivered(published), "a response in flight must be visible to its own spool");
        assertEquals(
                0,
                spool.discardExpired(Instant.now(), Duration.ofHours(4)),
                "age alone may not take back a file somebody is reading right now");
        assertFalse(out.failed(), "the sweep did not break the download it raced");

        out.release();
        delivery.join(Duration.ofSeconds(10));
        assertFalse(delivery.isAlive(), "the delivery never finished once the hold was released");
        assertArrayEquals(CONTENT, out.bytes(), "the caller got a truncated response and nothing said so");
        assertFalse(spool.isBeingDelivered(published), "the hold ends when the write does");

        assertEquals(
                1,
                spool.discardExpired(Instant.now(), Duration.ofHours(4)),
                "afterwards it is a leftover again, on the same age rule as before");
    }

    /**
     * The other way a response ends: the client hangs up. A hold that outlived its thread would keep every
     * abandoned download's customer file on the platform's disk forever, which is the opposite of what the
     * spool is for.
     */
    @Test
    void aResponseThatDiedHalfwayStopsHoldingItsFile(@TempDir Path directory) throws Exception {
        TransferSpool spool = new TransferSpool(directory, 1_000_000);
        Path published = publishAgedFile(spool, directory);
        OutputStream hungUp = new OutputStream() {

            @Override
            public void write(int one) throws IOException {
                throw new IOException("the client hung up");
            }

            @Override
            public void write(byte[] buffer, int offset, int length) throws IOException {
                throw new IOException("the client hung up");
            }
        };

        assertThrows(IOException.class, () -> spool.deliverTo(published, hungUp));
        assertFalse(spool.isBeingDelivered(published), "a dead response must not hold its file forever");
        assertEquals(
                1,
                spool.discardExpired(Instant.now(), Duration.ofHours(4)),
                "so the sweep is allowed to take it back on the age rule");
    }

    /**
     * A published download older than the window: the shape a collector would delete, and the one a reader must
     * be protected from.
     */
    /**
     * What a pull entry asks the spool before it sweeps. A pull's ledger row opens with no size and no
     * digest, so the spool is the only place that can say what the published file is — and it is measured
     * here rather than at the close, because the driver that would have closed it is the one that died.
     */
    @Test
    void leftoversMeasureAPublishedDownloadThatNobodyIsDelivering(@TempDir Path directory) throws Exception {
        TransferSpool spool = new TransferSpool(directory, 1_000_000);
        String id = "f6a1-0000";
        Files.createDirectories(directory.resolve("pulls"));
        Files.write(directory.resolve("pulls").resolve(id), CONTENT);

        SpoolLeftovers leftovers = spool.leftovers(Instant.now(), transferId -> true);

        assertEquals(1, leftovers.delivered().size());
        SpoolLeftovers.Delivered delivered = leftovers.delivered().getFirst();
        assertEquals(id, delivered.transferId());
        assertEquals(CONTENT.length, delivered.sizeBytes());
        assertEquals(ContentDigest.hex(CONTENT), delivered.sha256());
        assertTrue(leftovers.abandoned().isEmpty());
    }

    @Test
    void aPublishedDownloadBeingWrittenIntoAResponseIsNotALeftover(@TempDir Path directory) throws Exception {
        TransferSpool spool = new TransferSpool(directory, 1_000_000);
        Path published = publishAgedFile(spool, directory);
        SlowlyWrittenResponse out = new SlowlyWrittenResponse();
        Thread delivery = Thread.ofVirtual().start(() -> {
            try {
                spool.deliverTo(published, out);
            } catch (IOException failed) {
                out.recordFailure(failed);
            }
        });

        out.awaitFirstByte();
        assertTrue(
                spool.leftovers(Instant.now(), transferId -> true).delivered().isEmpty(),
                "a response in flight is not a leftover, however old its file is");

        out.release();
        delivery.join(Duration.ofSeconds(10));
        assertFalse(delivery.isAlive());
    }

    @Test
    void aDownloadWhoseRowAlreadyEndedIsNotOfferedAtAll(@TempDir Path directory) throws Exception {
        TransferSpool spool = new TransferSpool(directory, 1_000_000);
        Path published = publishAgedFile(spool, directory);

        assertTrue(Files.exists(published));
        assertTrue(
                spool.leftovers(Instant.now(), transferId -> false).delivered().isEmpty(),
                "the ledger is asked before the file is read, so a closed row costs nothing");
    }

    @Test
    void anExpiredHalfReceivedTransferIsReportedAbandonedAndALiveOneIsNot(@TempDir Path directory) throws Exception {
        TransferSpool spool = new TransferSpool(directory, 1_000_000);
        PartialTransfer.start(
                        directory,
                        "a7b2-0000",
                        directory.resolve("pulls").resolve("a7b2-0000"),
                        32,
                        "b".repeat(64),
                        CHUNK,
                        Instant.now().plusSeconds(60),
                        true)
                .close();
        PartialTransfer.start(
                        directory,
                        "b8c3-0000",
                        directory.resolve("pulls").resolve("b8c3-0000"),
                        32,
                        "b".repeat(64),
                        CHUNK,
                        Instant.now().plus(Duration.ofHours(2)),
                        true)
                .close();

        SpoolLeftovers expired = spool.leftovers(Instant.now().plus(Duration.ofMinutes(5)), transferId -> true);
        assertEquals(List.of("a7b2-0000"), expired.abandoned());
        assertTrue(expired.delivered().isEmpty());

        SpoolLeftovers ended = spool.leftovers(Instant.now().plus(Duration.ofMinutes(5)), transferId -> false);
        assertTrue(ended.abandoned().isEmpty(), "a row that already ended is not asked about either");
    }

    /**
     * The same protection the sweep gives the file, on the read that decides the row's fate. A transfer this
     * instance is still receiving has outlived its sidecar's deadline, not the transfer: reporting it abandoned
     * closes a live row FAILED while its driver keeps writing, and the finish that follows finds no row to
     * close — a delivered file with a permanently failed ledger row and a false terminal in the chain.
     */
    @Test
    void aTransferThisInstanceIsReceivingIsNotReportedAbandoned(@TempDir Path directory) throws Exception {
        TransferSpool spool = new TransferSpool(directory, 1_000_000);
        String id = "c9d4-0000";
        PartialTransfer.start(
                        directory,
                        id,
                        directory.resolve("pulls").resolve(id),
                        32,
                        "b".repeat(64),
                        CHUNK,
                        Instant.now().plusSeconds(2),
                        true)
                .close();
        spool.beginReceiving(id);

        assertTrue(
                spool.leftovers(Instant.now().plus(Duration.ofMinutes(5)), transferId -> true)
                        .abandoned()
                        .isEmpty(),
                "a receiving driver is not an orphan, whatever its sidecar's deadline says");

        spool.finishReceiving(id);
        assertEquals(
                List.of(id),
                spool.leftovers(Instant.now().plus(Duration.ofMinutes(5)), transferId -> true)
                        .abandoned(),
                "once the driver is done, the same deadline applies again");
    }

    private static Path publishAgedFile(TransferSpool spool, Path directory) throws IOException {
        Path published = spool.allocateDownload("0b9a0d3f-1c2e-4a5b-8d7c-6e5f4a3b2c1d");
        Files.write(published, CONTENT);
        Files.setLastModifiedTime(published, FileTime.from(Instant.now().minus(Duration.ofHours(9))));
        return published;
    }

    /** An answer that arrives a byte at a time, and stops until the test says it may carry on. */
    private static final class SlowlyWrittenResponse extends OutputStream {

        private final ByteArrayOutputStream written = new ByteArrayOutputStream();
        private final CountDownLatch firstByte = new CountDownLatch(1);
        private final CountDownLatch allowed = new CountDownLatch(1);
        private volatile boolean failed;

        @Override
        public void write(int one) throws IOException {
            firstByte.countDown();
            await();
            written.write(one);
        }

        @Override
        public void write(byte[] buffer, int offset, int length) throws IOException {
            firstByte.countDown();
            await();
            written.write(buffer, offset, length);
        }

        private void await() throws IOException {
            try {
                if (!allowed.await(10, TimeUnit.SECONDS)) {
                    throw new IOException("the test never released the response");
                }
            } catch (InterruptedException stalled) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted while holding the response open", stalled);
            }
        }

        void awaitFirstByte() throws InterruptedException {
            assertTrue(firstByte.await(10, TimeUnit.SECONDS), "nothing was ever written into the response");
        }

        void release() {
            allowed.countDown();
        }

        void recordFailure(IOException failed) {
            this.failed = true;
        }

        boolean failed() {
            return failed;
        }

        byte[] bytes() {
            return written.toByteArray();
        }
    }

    @Test
    void anUnusedSpoolHasNothingToCollectAndSaysSoQuietly(@TempDir Path directory) {
        assertEquals(0, new TransferSpool(directory, 1_000_000).discardExpired(Instant.now(), Duration.ofHours(4)));
    }

    @Test
    void aCollectWindowThatIsNotPositiveIsRefused(@TempDir Path directory) {
        TransferSpool spool = new TransferSpool(directory, 1_000_000);

        assertThrows(IllegalArgumentException.class, () -> spool.discardExpired(Instant.now(), Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> spool.discardExpired(Instant.now(), null));
    }

    private static void assertArrayEqual(byte[] expected, byte[] actual) {
        assertEquals(expected.length, actual.length);
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], actual[i], "byte " + i);
        }
    }
}
