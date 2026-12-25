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

import com.lightningpom.asset.core.transfer.SpoolLeftoverSource;
import com.lightningpom.asset.core.transfer.SpoolLeftovers;
import com.lightningpom.core.security.Digests;
import com.lightningpom.protocol.OpaqueBytes;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * The control plane's own ground for files that are crossing it.
 *
 * <p>A push is declared by size and whole-file digest before its first block moves, so an upload cannot be
 * forwarded as a stream: somebody has to hold the bytes and measure them first. This is where they are held
 * and measured; the same directory holds a pull's published file between "verified" and "delivered".
 *
 * <p>The copy is bounded and buffered: memory-buffering a whole upload is a denial of service, and an
 * uncapped copy is the same thing wearing a different hat; BUFFER_BYTES bounds neither alone.
 */
public final class TransferSpool implements SpoolLeftoverSource {

    /** The transfer id becomes a file name here, so it is held to the same alphabet the spool already uses. */
    private static final Pattern TRANSFER_ID = Pattern.compile("[0-9a-fA-F-]{1,64}");

    private static final int BUFFER_BYTES = 8_192;

    /** The directory the rollback backups live under, kept apart from the transfer working area. */
    private final Path directory;

    private final long maxBytes;

    /**
     * The whole ground's ceiling, which is a different question from {@link #maxBytes}.
     *
     * <p>{@code maxBytes} is how large one file may be; this is how much the ground may hold altogether. The
     * two are separate because the second exists for the rollback backups: a release may keep a
     * hundred backups of modest size, and a ceiling that only looked at one file would never notice that
     * the hundred together do not fit.
     */
    private final long maxTotalBytes;

    /**
     * The published files some thread is writing into a response right now. Keyed by path because that is what
     * the collector walks; emptied when the write ends, so it holds the downloads in flight and nothing else.
     */
    private final Set<Path> delivering = ConcurrentHashMap.newKeySet();

    /**
     * The transfer ids whose partial is being written right now. The collector's {@code keep} set: a
     * partial that is moving must not be taken back because its age or its sidecar's deadline says so.
     */
    private final Set<String> receiving = ConcurrentHashMap.newKeySet();

    public TransferSpool(Path directory, long maxBytes) {
        this(directory, maxBytes, maxBytes * 8L);
    }

    public TransferSpool(Path directory, long maxBytes, long maxTotalBytes) {
        if (maxBytes <= 0) {
            throw new IllegalArgumentException("the spool needs a positive byte ceiling");
        }
        if (maxTotalBytes < maxBytes) {
            throw new IllegalArgumentException(
                    "the spool's whole-ground ceiling must be at least its one-file ceiling");
        }
        this.directory = directory;
        this.maxBytes = maxBytes;
        this.maxTotalBytes = maxTotalBytes;
    }

    public Path directory() {
        return directory;
    }

    /**
     * Land an upload and report what landed.
     *
     * <p>Size and digest come out of the same pass that writes the bytes: a push declares both before its first
     * block moves, and re-reading the file to find out what it holds would be a second chance to differ.
     *
     * @throws UploadTooLargeException when the bytes keep coming past the ceiling; nothing is left behind
     * @throws IllegalArgumentException when the part is empty, because a zero block transfer cannot end
     */
    public Spooled receive(InputStream content) {
        Path target = uploadPath(UUID.randomUUID().toString());
        boolean complete = false;

        try {
            Spooled landed = copyAndMeasure(content, target);
            if (landed.sizeBytes() == 0) {
                throw new IllegalArgumentException("the uploaded file is empty");
            }
            complete = true;
            return landed;
        } catch (IOException lost) {
            throw new IllegalStateException("the upload could not be spooled to " + directory, lost);
        } finally {
            if (!complete) {
                discard(target);
            }
        }
    }

    /**
     * Where a pull's file is published before it is written to a response. The parent directory is created
     * here, because publishing is a rename and a rename into a missing directory is an error.
     */
    public Path allocateDownload(String transferId) {
        requireTransferId(transferId);
        Path pulls = directory.resolve("pulls");
        try {
            Files.createDirectories(pulls);
        } catch (IOException e) {
            throw new IllegalStateException("cannot prepare the download spool at " + pulls, e);
        }
        return pulls.resolve(transferId);
    }

    /** Take back what an interrupted process left; delegated to the collector helper. */
    public int discardExpired(Instant now, Duration keep) {
        if (keep == null || keep.isNegative() || keep.isZero()) {
            throw new IllegalArgumentException("the spool needs a positive keep window to collect against");
        }
        return TransferSpoolCollector.discardExpired(directory, receiving, delivering, now, keep);
    }

    /**
     * Marks a transfer being written here so a concurrent sweep leaves it alone; paired with {@link #finishReceiving}.
     */
    public void beginReceiving(String transferId) {
        requireTransferId(transferId);
        receiving.add(transferId);
    }

    public void finishReceiving(String transferId) {
        receiving.remove(transferId);
    }

    /** The leftovers whose driver is gone, as facts rather than as files to delete. */
    @Override
    public SpoolLeftovers leftovers(Instant now, Predicate<String> stillInFlight) {
        return TransferSpoolCollector.leftovers(directory, delivering, receiving, now, stillInFlight);
    }

    /**
     * Write a published download out, and hold it against the collector while doing so.
     *
     * <p>The copy lives here rather than in the controller because the holding is only worth anything if the
     * thread reading the file is also the thread that registered it: an endpoint that forgot to call
     * {@code hold} would put the truncated-response bug back with a test still passing. The set is emptied in a
     * {@code finally}, so its size is the number of downloads in flight, not a record of everything downloaded.
     *
     * <p>The handle is opened <em>before</em> the file is put in the set. Registering first left a window in
     * which the sweep could read an absent mark and delete the path before this method opened it; opening
     * first means a delete that slips in either fails (Windows, where the open handle is a share violation)
     * or unlinks a file this stream is already reading (POSIX). The mark still covers the whole write.
     */
    public void deliverTo(Path published, OutputStream out) throws IOException {
        try (InputStream in = Files.newInputStream(published)) {
            delivering.add(published);
            try {
                in.transferTo(out);
            } finally {
                delivering.remove(published);
            }
        }
    }

    /**
     * True while some thread is writing this file into a response. Public because a caller that wants to delete
     * a published file has to be able to ask the same question the collector asks, rather than inventing one.
     */
    public boolean isBeingDelivered(Path published) {
        return delivering.contains(published);
    }

    /**
     * Delete, swallowing the failure. Called from paths that are already failing, where a second exception
     * would bury the reason the transfer died.
     */
    public void discard(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException bestEffortFailure) {
            // The collector and the operator's own cleanup have the file's path; nothing useful is left to do
            // from here, and throwing would replace the real failure with this one.

            System.getLogger(TransferSpool.class.getName())
                    .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
        }
    }

    /**
     * Where one release's backup of one file is kept.
     *
     * <p>Backups live under their own directory rather than in the transfer spool's working area, and the
     * collector never touches them: a backup is not a leftover, it is the only copy of a file that is
     * about to be overwritten, and it lives exactly as long as the release's retention window says.
     *
     * <p>The ground is created here because publishing a backup is a rename into it, and a rename into a
     * missing directory is an error.
     */
    public Path allocateBackup(UUID releaseId, UUID targetId, String relativePath) {
        return TransferBackupPaths.allocateBackup(directory, releaseId, targetId, relativePath);
    }

    /**
     * The reference a row stores for one backup.
     *
     * <p>Relative, because the row travels between instances and an absolute path would name a directory
     * that only exists on the machine that wrote it.
     */
    public String backupReference(UUID releaseId, UUID targetId, String relativePath) {
        return releaseId + "/" + targetId + "/" + relativePath;
    }

    /**
     * The ground one stored reference names.
     *
     * @throws IllegalArgumentException when the reference climbs out of the ground
     */
    public Path resolveBackup(String reference) {
        return TransferBackupPaths.resolveBackup(directory, reference);
    }

    /**
     * How much of the ground is spoken for right now.
     *
     * <p>Measured rather than counted, because the ground holds what the deployments dropped there: an
     * upload that was never pushed, a published download that was never collected, and the backups of the
     * releases still inside their retention window.
     */
    public long usedBytes() {
        if (!Files.isDirectory(directory)) {
            return 0L;
        }
        long total = 0L;
        try (var tree = Files.walk(directory)) {
            for (Path path : tree.toList()) {
                if (Files.isRegularFile(path)) {
                    try {
                        total += Files.size(path);
                    } catch (IOException bestEffortFailure) {
                        // A file this process cannot measure is a file it does not count; the next check
                        // walks the ground again and may measure it then.

                        System.getLogger(TransferSpool.class.getName())
                                .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
                    }
                }
            }
        } catch (IOException _) {
            return total;
        }
        return total;
    }

    /**
     * Whether {@code bytes} more still fit on the ground.
     *
     * <p>The question is asked before a release starts capturing and again as it captures, because the
     * size of a backup is only known once the old file has been read.
     */
    public boolean hasRoomFor(long bytes) {
        if (bytes < 0) {
            throw new IllegalArgumentException("a room check cannot ask about a negative size");
        }
        return usedBytes() + bytes <= maxTotalBytes;
    }

    /**
     * Takes back every backup of one release.
     *
     * <p>The whole release goes at once: a backup that is half its release is not a state anybody can roll
     * back to, because the missing half would read as "this file was never touched".
     */
    public void discardBackups(UUID releaseId) {
        TransferBackupPaths.discardBackups(directory, releaseId);
    }

    /**
     * One upload as it arrived: the file to push from, and the two numbers the transfer will be declared
     * with. Held together because they are the answer to one measurement — a caller holding only the path
     * would have to hash it again to get them.
     */
    public record Spooled(Path file, long sizeBytes, OpaqueBytes sha256) {

        public Spooled {
            if (sizeBytes < 0) {
                throw new IllegalArgumentException("a spooled upload cannot have negative size");
            }
        }
    }

    private Spooled copyAndMeasure(InputStream content, Path target) throws IOException {
        // Per call, not a field: MessageDigest is not thread-safe and this object is one bean serving
        // every request in the process.
        MessageDigest digest = Digests.newSha256();
        byte[] buffer = new byte[BUFFER_BYTES];
        long copied = 0;

        try (OutputStream out = Files.newOutputStream(target)) {
            int read;
            while ((read = content.read(buffer)) > 0) {
                copied += read;
                if (copied > maxBytes) {
                    throw new UploadTooLargeException(
                            "an upload may not exceed " + maxBytes + " bytes in this deployment");
                }
                digest.update(buffer, 0, read);
                out.write(buffer, 0, read);
            }
        }
        return new Spooled(target, copied, OpaqueBytes.of(digest.digest()));
    }

    private Path uploadPath(String name) {
        Path uploads = directory.resolve("uploads");
        try {
            Files.createDirectories(uploads);
        } catch (IOException e) {
            throw new IllegalStateException("cannot prepare the upload spool at " + uploads, e);
        }
        return uploads.resolve(name);
    }

    private static void requireTransferId(String transferId) {
        if (transferId == null || !TRANSFER_ID.matcher(transferId).matches()) {
            throw new IllegalArgumentException(
                    "a transfer id is used as a file name, so it must match " + TRANSFER_ID + "; got: " + transferId);
        }
    }
}
