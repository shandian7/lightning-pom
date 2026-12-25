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

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

/**
 * A file being received in blocks, and the only reason the agent ever holds a half-written target.
 *
 * <p>Three properties are the whole design:
 *
 * <ul>
 *   <li><b>nothing is published until the whole-file digest matches.</b> A mismatch deletes the partial and
 *       says so, rather than leaving a corrupt file at the target.
 *   <li><b>a block is defined by its index, not by arrival order.</b> Writing index 7 lands at offset
 *       {@code 7 * chunkBytes}, so a retransmit rewrites the same bytes and a resume only has to fill the
 *       holes — which is also why the receiver verifies the block digest before writing rather than trusting
 *       the peer to have re-read the right slice.
 *   <li><b>the received bitmap survives the process.</b> It lives in a sidecar written at checkpoints rather
 *       than after every block, so a crash loses only the blocks a resume would ask for anyway.
 * </ul>
 *
 * <p>The partial and its sidecar live in the agent's own workspace, never next to the target: a half file
 * in the exposed tree is visible to whoever reads that tree.
 */
public final class PartialTransfer implements AutoCloseable {

    private static final String STATE_VERSION = "lightningpom-partial-1";

    /**
     * How many blocks may arrive between two sidecar writes.
     *
     * <p>The sidecar holds the whole received bitmap, so rewriting it after every block is quadratic in the
     * file's block count. A checkpoint every 256 blocks bounds the write amplification: a process that dies
     * loses at most the 256 blocks since the last checkpoint, and the peer resends exactly those.
     */
    static final int SIDECAR_CHECKPOINT_BLOCKS = 256;

    /**
     * The smallest block size a receiver will accept.
     *
     * <p>Each block costs one acknowledgement and one bitmap slot. The protocol layer still accepts 1 byte so
     * old peers can be spoken to, but a receiver building a partial at that geometry would spend the whole
     * transfer's budget on per-block bookkeeping; refusing here, with a sentence naming the floor, is cheaper
     * than timing out at block 30 000. The protocol's {@code 1..MAX} stays untouched, so this is a policy of
     * this receiver rather than a wire change.
     */
    public static final int MIN_CHUNK_BYTES = 4096;

    private final Path workspace;
    private final String transferId;
    private final Path target;
    private final long sizeBytes;
    private final String fileSha256;
    private final int chunkBytes;
    private final Instant expiresAt;
    private final boolean replaceExisting;
    private final Path partial;
    private final Path sidecar;
    private final FileChannel channel;
    private final BitSet received;
    private final int blockCount;
    /** Successful sidecar writes, exposed to the test that pins the checkpoint policy. */
    private int sidecarWrites;

    private PartialTransfer(
            Path workspace,
            String transferId,
            Path target,
            long sizeBytes,
            String fileSha256,
            int chunkBytes,
            Instant expiresAt,
            boolean replaceExisting,
            FileChannel channel,
            BitSet received) {
        this.workspace = workspace;
        this.transferId = transferId;
        this.target = target;
        this.sizeBytes = sizeBytes;
        this.fileSha256 = fileSha256;
        this.chunkBytes = chunkBytes;
        this.expiresAt = expiresAt;
        this.replaceExisting = replaceExisting;
        this.channel = channel;
        this.received = received;
        this.partial = workspace.resolve(transferId + ".partial");
        this.sidecar = workspace.resolve(transferId + ".meta");
        this.blockCount = (int) ((sizeBytes + chunkBytes - 1) / chunkBytes);
    }

    /**
     * Starts a transfer. An existing partial for the same id is not silently reused: resuming has to go
     * through {@link #resume}, which checks that the file behind this id is the same file.
     */
    public static PartialTransfer start(
            Path workspace,
            String transferId,
            Path target,
            long sizeBytes,
            String fileSha256,
            int chunkBytes,
            Instant expiresAt,
            boolean replaceExisting)
            throws IOException {
        Files.createDirectories(workspace);
        Path partial = workspace.resolve(transferId + ".partial");
        if (Files.exists(partial)) {
            throw new FileRejectedException("a partial file is already open for transfer " + transferId);
        }
        requireValid(transferId, sizeBytes, fileSha256, chunkBytes, expiresAt);

        FileChannel channel = FileChannel.open(partial, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        PartialTransfer transfer = new PartialTransfer(
                workspace,
                transferId,
                target,
                sizeBytes,
                fileSha256,
                chunkBytes,
                expiresAt,
                replaceExisting,
                channel,
                new BitSet());
        try {
            channel.truncate(sizeBytes);
            transfer.writeSidecar();
        } catch (IOException | RuntimeException e) {
            transfer.close();
            Files.deleteIfExists(partial);
            throw e;
        }
        return transfer;
    }

    /**
     * Continues the transfer with this id if — and only if — the peer is sending the same bytes the
     * sidecar describes. A different digest, size or chunking is a different file wearing the same name,
     * and picking it up would splice two histories into one file.
     */
    public static PartialTransfer resume(
            Path workspace,
            String transferId,
            Path target,
            long sizeBytes,
            String fileSha256,
            int chunkBytes,
            Instant expiresAt,
            boolean replaceExisting)
            throws IOException {
        Path sidecar = workspace.resolve(transferId + ".meta");
        if (!Files.isRegularFile(sidecar)) {
            throw new FileRejectedException("nothing to resume for transfer " + transferId);
        }
        Sidecar state = Sidecar.read(sidecar);
        if (!state.matches(transferId, target, sizeBytes, fileSha256, chunkBytes)) {
            throw new FileRejectedException("transfer " + transferId + " already exists here carrying a"
                    + " different file; its id cannot be reused for other bytes");
        }
        // The sidecar is the authority on this transfer's own terms. The caller's expiresAt and
        // replaceExisting are untrusted inputs on a resume: accepting them would let a peer extend its
        // deadline indefinitely or turn a create-only transfer into one that overwrites the target.
        // requireValid also refuses a sidecar whose original deadline has already passed.
        requireValid(transferId, sizeBytes, fileSha256, chunkBytes, state.expiresAt());
        Path partial = workspace.resolve(transferId + ".partial");
        if (!Files.isRegularFile(partial)) {
            throw new FileRejectedException("the partial file behind transfer " + transferId + " is gone");
        }
        FileChannel channel = FileChannel.open(partial, StandardOpenOption.WRITE);
        return new PartialTransfer(
                workspace,
                transferId,
                target,
                sizeBytes,
                fileSha256,
                chunkBytes,
                state.expiresAt(),
                state.replaceExisting(),
                channel,
                state.received());
    }

    /**
     * The single entry point a receiver needs: resume if this id is already under way here, start if it is
     * not.
     *
     * <p>Decided by asking the disk instead of by catching a failure from the other branch. A fallback that
     * swallows "this id carries a different file" and then reports "already open" would turn the one
     * rejection a peer most needs to hear into a confusing one.
     */
    public static PartialTransfer open(
            Path workspace,
            String transferId,
            Path target,
            long sizeBytes,
            String fileSha256,
            int chunkBytes,
            Instant expiresAt,
            boolean replaceExisting)
            throws IOException {
        if (Files.isRegularFile(workspace.resolve(transferId + ".meta"))) {
            return resume(workspace, transferId, target, sizeBytes, fileSha256, chunkBytes, expiresAt, replaceExisting);
        }
        return start(workspace, transferId, target, sizeBytes, fileSha256, chunkBytes, expiresAt, replaceExisting);
    }

    public String transferId() {
        return transferId;
    }

    public int blockCount() {
        return blockCount;
    }

    public boolean hasBlock(int index) {
        return index >= 0 && index < blockCount && received.get(index);
    }

    /** Indices still missing, as the answer to a peer that asks what it should send again. */
    public List<Integer> missingBlocks() {
        List<Integer> missing = new ArrayList<>();
        for (int index = 0; index < blockCount; index++) {
            if (!received.get(index)) {
                missing.add(index);
            }
        }
        return missing;
    }

    /**
     * The highest index up to which nothing is missing, or {@code -1} when block 0 has not arrived.
     *
     * <p>An ack reports a prefix, not a set, so a receiver that has 0, 1 and 3 has acknowledged through 1:
     * the peer keeps 2 and sends 3 again at its leisure rather than being told the hole was filled.
     */
    public int contiguousThrough() {
        int through = -1;
        while (received.get(through + 1)) {
            through++;
        }
        return through;
    }

    /**
     * Bytes actually on disk for this transfer, which is not {@code received.cardinality() * chunkBytes}:
     * the last block is short whenever the file does not divide evenly, and an ack that promises more than
     * arrived is worse than no ack at all.
     */
    public long bytesReceived() {
        long bytes = 0;
        for (int index = 0; index < blockCount; index++) {
            if (received.get(index)) {
                bytes += index == blockCount - 1 ? sizeBytes - (long) index * chunkBytes : chunkBytes;
            }
        }
        return bytes;
    }

    /**
     * Writes one block at the offset its index implies, after checking the block digest the peer claimed.
     */
    public void writeBlock(int index, byte[] block, String blockSha256) throws IOException {
        if (index < 0 || index >= blockCount) {
            throw new FileRejectedException("block " + index + " is outside a file of " + blockCount + " blocks");
        }
        int expectedLength = index == blockCount - 1 ? (int) (sizeBytes - (long) index * chunkBytes) : chunkBytes;
        if (block.length != expectedLength) {
            throw new FileRejectedException(
                    "block " + index + " holds " + block.length + " bytes, expected " + expectedLength);
        }
        if (!ContentDigest.hex(block).equalsIgnoreCase(blockSha256)) {
            throw new FileRejectedException("block " + index + " does not match the digest the peer sent for it");
        }

        ByteBuffer buffer = ByteBuffer.wrap(block);
        long offset = (long) index * chunkBytes;
        while (buffer.hasRemaining()) {
            int written = channel.write(buffer, offset);
            if (written <= 0) {
                throw new IOException("the disk stopped accepting bytes for block " + index);
            }
            offset += written;
        }
        received.set(index);
        // A checkpoint, not a journal: the bitmap is only durable every {@link #SIDECAR_CHECKPOINT_BLOCKS}
        // blocks and on the last one, which turns the sidecar's cost from quadratic into linear. A crash can
        // only forget blocks that a resume would have asked for anyway.
        if (index % SIDECAR_CHECKPOINT_BLOCKS == 0 || index == blockCount - 1) {
            writeSidecar();
        }
    }

    /**
     * Publishes: fsync the partial, verify the whole file, then rename it into place.
     *
     * <p>The order is the point. The rename is atomic on both a POSIX filesystem and NTFS, so a reader of
     * the target path sees either the previous content or the complete new file, never the middle.
     *
     * <p><b>One volume</b> is part of that promise, not an implementation detail: a rename that crosses a
     * filesystem is not a rename, and both platforms say so by refusing. Refusing is the only honest answer —
     * copying instead would publish a file the reader can catch half-written, which is what this method exists
     * to prevent. A deployment that wants its download targets on another mount has to move the spool too.
     */
    public void publish() throws IOException {
        if (received.cardinality() != blockCount) {
            throw new FileRejectedException(
                    missingBlocks().size() + " of " + blockCount + " blocks are still missing; nothing to publish");
        }
        // The last block has already checkpointed; this repeats it so a crash between the flush and the rename
        // still leaves a sidecar that describes every block, and a resume of an unpublished file is exact.
        writeSidecar();
        channel.force(true);
        channel.close();

        if (Files.size(partial) != sizeBytes) {
            discard();
            throw new FileRejectedException(
                    "the partial is " + Files.size(partial) + " bytes, the transfer" + " promised " + sizeBytes);
        }
        String actual = ContentDigest.hexOfEntireFile(partial);
        if (!actual.equalsIgnoreCase(fileSha256)) {
            discard();
            throw new FileRejectedException("content does not match the agreed digest; expected " + fileSha256 + " got "
                    + actual + " — the partial has been deleted");
        }

        List<StandardCopyOption> options = new ArrayList<>();
        options.add(StandardCopyOption.ATOMIC_MOVE);
        if (replaceExisting) {
            options.add(StandardCopyOption.REPLACE_EXISTING);
        } else if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new FileRejectedException("the target already exists and this transfer may not replace it");
        }
        try {
            Files.move(partial, target, options.toArray(new StandardCopyOption[0]));
        } catch (AtomicMoveNotSupportedException _) {
            throw new FileRejectedException("an atomic publish needs the partial and the target on one volume:" + " "
                    + partial + " -> " + target);
        }
        Files.deleteIfExists(sidecar);
    }

    /** Drops the partial and its sidecar; used for an explicit cancel, where the peer wants it gone. */
    public void abort() throws IOException {
        close();
        Files.deleteIfExists(partial);
        Files.deleteIfExists(sidecar);
    }

    @Override
    public void close() throws IOException {
        if (channel.isOpen()) {
            if (!received.isEmpty() && Files.exists(sidecar)) {
                // Closing is how a session that ends mid-transfer releases its handle; checkpoint first, so the
                // resume that follows does not re-request up to a checkpoint's worth of blocks already on disk.
                // An empty bitmap is not written: start() already recorded it, and a caller that closes an
                // untouched transfer should not leave a second, identical sidecar behind. A sidecar that is gone
                // belongs to a handle that has been superseded — the id was resumed and published elsewhere —
                // and writing one back would block that id until the collector took it.
                writeSidecar();
            }
            channel.close();
        }
    }

    private void discard() throws IOException {
        close();
        Files.deleteIfExists(partial);
        Files.deleteIfExists(sidecar);
    }

    private void writeSidecar() throws IOException {
        String body = String.join(
                        "\n",
                        STATE_VERSION,
                        transferId,
                        target.toString(),
                        Long.toString(sizeBytes),
                        fileSha256,
                        Integer.toString(chunkBytes),
                        Long.toString(expiresAt.getEpochSecond()),
                        Boolean.toString(replaceExisting),
                        HexFormat.of().withUpperCase().formatHex(toBytes(received)))
                + "\n";
        Path tmp = sidecar.resolveSibling(sidecar.getFileName() + ".writing");
        Files.writeString(
                tmp,
                body,
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE);
        Files.move(tmp, sidecar, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        sidecarWrites++;
    }

    /**
     * How many times the sidecar has been written, so the checkpoint policy is an observable fact rather than a
     * reading of the code. Package-private: no production caller has a question this answers.
     */
    int sidecarWriteCount() {
        return sidecarWrites;
    }

    private static void requireValid(
            String transferId, long sizeBytes, String fileSha256, int chunkBytes, Instant expiresAt) {
        if (transferId == null || !transferId.matches("[0-9a-fA-F-]{1,64}")) {
            throw new FileRejectedException("transfer id must be hex or a uuid, not '" + transferId + "'");
        }
        if (sizeBytes <= 0) {
            throw new FileRejectedException("a transfer must declare a positive size");
        }
        if (chunkBytes < MIN_CHUNK_BYTES) {
            throw new FileRejectedException("chunk size must be at least " + MIN_CHUNK_BYTES + " bytes, got "
                    + chunkBytes + ": smaller blocks turn one file into a per-block acknowledgement and bitmap"
                    + " update, and the receiver refuses the geometry before the transfer starts");
        }
        if (fileSha256 == null || !fileSha256.matches("[0-9a-fA-F]{64}")) {
            throw new FileRejectedException("the file digest must be 64 hex characters");
        }
        if (expiresAt == null || expiresAt.isBefore(Instant.now().minusSeconds(1))) {
            throw new FileRejectedException("the transfer must expire in the future");
        }
    }

    private static byte[] toBytes(BitSet bits) {
        long[] words = bits.toLongArray();
        byte[] out = new byte[words.length * 8];
        for (int index = 0; index < words.length; index++) {
            for (int byteIndex = 0; byteIndex < 8; byteIndex++) {
                out[index * 8 + byteIndex] = (byte) (words[index] >>> (8 * byteIndex));
            }
        }
        return out;
    }

    private static BitSet fromBytes(byte[] value) {
        long[] words = new long[value.length / 8];
        for (int index = 0; index < words.length; index++) {
            long word = 0;
            for (int byteIndex = 0; byteIndex < 8; byteIndex++) {
                word |= (value[index * 8 + byteIndex] & 0xFFL) << (8 * byteIndex);
            }
            words[index] = word;
        }
        return BitSet.valueOf(words);
    }

    /**
     * How long a file with no sidecar is given before the collector takes it.
     *
     * <p>There is exactly one moment at which a partial or a sidecar temp legitimately exists without its
     * {@code .meta}: inside {@link #start}, between opening the partial and renaming the first sidecar into
     * place — a few syscalls. A minute is orders of magnitude above that window and far below any transfer's
     * stated expiry, so it separates "being written right now" from "the process that was writing it is
     * gone" without asking the deployment for another number.
     */
    static final Duration ORPHAN_GRACE = Duration.ofMinutes(1);

    /**
     * Deletes transfer files whose deadline has passed, and files whose sidecar never landed, returning how
     * many went. Ids in {@code keep} are never touched — a live file handle must not be pulled out from under
     * a transfer in progress.
     *
     * <p>Expiry is the peer's own promise ({@code expiresAt} arrives with the open), so that half is a
     * janitor working to a deadline somebody else agreed to, not a guess.
     *
     * <p>The other half is a state a crash can leave: a partial with no sidecar at all (killed before the
     * first sidecar rename) and the {@code .meta.writing} temp of that same rename. Neither can ever be
     * resumed — {@link #resume} refuses without a sidecar — and the partial blocks its id for every later
     * transfer, so both are garbage rather than somebody's resumable work. They are taken once they are older
     * than {@link #ORPHAN_GRACE}, which keeps this from racing a {@link #start} between two syscalls.
     */
    public static int collect(Path workspace, Instant now, Set<String> keep) {
        if (!Files.isDirectory(workspace)) {
            return 0;
        }
        int discarded = 0;
        try (var entries = Files.list(workspace)) {
            for (Path entry : entries.filter(
                            path -> path.getFileName().toString().endsWith(".meta"))
                    .toList()) {
                String transferId = entry.getFileName().toString().replaceFirst("\\.meta$", "");
                if (keep.contains(transferId)) {
                    continue;
                }
                try {
                    Sidecar state = Sidecar.read(entry);
                    if (state.expiresAt().isBefore(now)) {
                        Files.deleteIfExists(entry);
                        Files.deleteIfExists(workspace.resolve(state.transferId() + ".partial"));
                        Files.deleteIfExists(workspace.resolve(state.transferId() + ".meta.writing"));
                        discarded++;
                    }
                } catch (IOException | RuntimeException bestEffortFailure) {
                    // A sidecar we cannot read is not something to delete on a hunch; leave it and let the
                    // next run report it.

                    System.getLogger(PartialTransfer.class.getName())
                            .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
                }
            }
        } catch (IOException _) {
            return discarded;
        }
        Instant cutoff = now.minus(ORPHAN_GRACE);
        try (var entries = Files.list(workspace)) {
            for (Path entry : entries.toList()) {
                String name = entry.getFileName().toString();
                String transferId;
                if (name.endsWith(".partial")) {
                    transferId = name.substring(0, name.length() - ".partial".length());
                } else if (name.endsWith(".meta.writing")) {
                    transferId = name.substring(0, name.length() - ".meta.writing".length());
                } else {
                    continue;
                }
                if (keep.contains(transferId) || Files.exists(workspace.resolve(transferId + ".meta"))) {
                    continue;
                }
                try {
                    if (Instant.ofEpochMilli(Files.getLastModifiedTime(entry).toMillis())
                            .isBefore(cutoff)) {
                        Files.deleteIfExists(entry);
                        discarded++;
                    }
                } catch (IOException bestEffortFailure) {
                    // Somebody else got there first, or the filesystem disagreed; a stale leftover is not a
                    // reason to fail the transfer that asked for this sweep.

                    System.getLogger(PartialTransfer.class.getName())
                            .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
                }
            }
        } catch (IOException _) {
            return discarded;
        }
        return discarded;
    }

    /**
     * The ids whose sidecar says their own deadline has passed, without deleting anything.
     *
     * <p>Exists for the spool reconciler: a driver that died before the file was whole leaves nothing but a
     * sidecar and a partial, and its deadline is the only statement about when that attempt ended. The
     * collector deletes these; this reader lets somebody close the ledger row first.
     */
    public static Set<String> expiredTransferIds(Path workspace, Instant now) {
        if (!Files.isDirectory(workspace)) {
            return Set.of();
        }
        Set<String> expired = new HashSet<>();
        try (var entries = Files.list(workspace)) {
            for (Path entry : entries.filter(
                            path -> path.getFileName().toString().endsWith(".meta"))
                    .toList()) {
                try {
                    Sidecar state = Sidecar.read(entry);
                    if (state.expiresAt().isBefore(now)) {
                        expired.add(state.transferId());
                    }
                } catch (IOException | RuntimeException bestEffortFailure) {
                    // An unreadable sidecar is not evidence either way; collect leaves it for a human, and so
                    // does this reader.

                    System.getLogger(PartialTransfer.class.getName())
                            .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
                }
            }
        } catch (IOException _) {
            return expired;
        }
        return expired;
    }

    /**
     * The workspace holding half-received files. Kept away from the exposed roots on purpose.
     */
    public static Path workspaceUnder(Path dataDirectory) {
        return dataDirectory.resolve("file-partials");
    }

    private record Sidecar(
            String transferId,
            String target,
            long sizeBytes,
            String fileSha256,
            int chunkBytes,
            Instant expiresAt,
            boolean replaceExisting,
            BitSet received) {

        boolean matches(String otherId, Path otherTarget, long otherSize, String otherDigest, int otherChunks) {
            return transferId.equals(otherId)
                    && target.equals(otherTarget.toString())
                    && sizeBytes == otherSize
                    && fileSha256.equalsIgnoreCase(otherDigest)
                    && chunkBytes == otherChunks;
        }

        static Sidecar read(Path sidecar) throws IOException {
            List<String> lines = Files.readAllLines(sidecar, StandardCharsets.UTF_8);
            if (lines.size() != 9 || !STATE_VERSION.equals(lines.getFirst())) {
                throw new IOException("sidecar " + sidecar + " is not a " + STATE_VERSION + " record");
            }
            return new Sidecar(
                    lines.get(1),
                    lines.get(2),
                    Long.parseLong(lines.get(3)),
                    lines.get(4),
                    Integer.parseInt(lines.get(5)),
                    Instant.ofEpochSecond(Long.parseLong(lines.get(6))),
                    Boolean.parseBoolean(lines.get(7)),
                    fromBytes(HexFormat.of().withUpperCase().parseHex(lines.get(8))));
        }
    }
}
