package com.lightningpom.asset.controlplane.transfer;

import com.lightningpom.asset.core.transfer.SpoolLeftovers;
import com.lightningpom.session.transfer.ContentDigest;
import com.lightningpom.session.transfer.PartialTransfer;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/** Leftover detection and age-based collection for {@link TransferSpool}. */
final class TransferSpoolCollector {

    private TransferSpoolCollector() {}

    static int discardExpired(Path directory, Set<String> receiving, Set<Path> delivering, Instant now, Duration keep) {
        if (keep == null || keep.isNegative() || keep.isZero()) {
            throw new IllegalArgumentException("the spool needs a positive keep window to collect against");
        }
        int halfReceived = PartialTransfer.collect(directory, now, Set.copyOf(receiving));
        return halfReceived + discardPublishedBefore(directory, delivering, now.minus(keep));
    }

    static SpoolLeftovers leftovers(
            Path directory, Set<Path> delivering, Set<String> receiving, Instant now, Predicate<String> stillInFlight) {
        List<SpoolLeftovers.Delivered> delivered = new ArrayList<>();
        Path pulls = directory.resolve("pulls");
        if (Files.isDirectory(pulls)) {
            try (var entries = Files.list(pulls)) {
                for (Path file : entries.toList()) {
                    if (!Files.isRegularFile(file) || delivering.contains(file)) {
                        continue;
                    }
                    String transferId = file.getFileName().toString();
                    if (!stillInFlight.test(transferId)) {
                        continue;
                    }
                    try {
                        delivered.add(new SpoolLeftovers.Delivered(
                                transferId, Files.size(file), ContentDigest.hexOfEntireFile(file)));
                    } catch (IOException bestEffortFailure) {
                        // A file we cannot read is not evidence; the age sweep will take it eventually.

                        System.getLogger(TransferSpool.class.getName())
                                .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
                    }
                }
            } catch (IOException _) {
                return new SpoolLeftovers(delivered, List.of());
            }
        }
        List<String> abandoned = new ArrayList<>();
        for (String transferId : PartialTransfer.expiredTransferIds(directory, now)) {
            // The same protection discardExpired gives the file: a transfer this instance is still receiving
            // has outlived its sidecar's deadline, not the transfer. Reporting it abandoned would close a live
            // row FAILED while its driver keeps writing, and the finish that follows would find no row to close.
            if (!receiving.contains(transferId) && stillInFlight.test(transferId)) {
                abandoned.add(transferId);
            }
        }
        return new SpoolLeftovers(delivered, abandoned);
    }

    static int discardPublishedBefore(Path directory, Set<Path> delivering, Instant cutoff) {
        Path pulls = directory.resolve("pulls");
        if (!Files.isDirectory(pulls)) {
            return 0;
        }
        int dropped = 0;
        try (var entries = Files.list(pulls)) {
            for (Path file : entries.toList()) {
                try {
                    if (Files.isRegularFile(file)
                            && Instant.ofEpochMilli(
                                            Files.getLastModifiedTime(file).toMillis())
                                    .isBefore(cutoff)
                            && !delivering.contains(file)) {
                        Files.deleteIfExists(file);
                        dropped++;
                    }
                } catch (IOException bestEffortFailure) {
                    // Somebody else got to it first, or the filesystem disagreed; a stale temp file is not a
                    // reason to fail the download that was asked for.

                    System.getLogger(TransferSpool.class.getName())
                            .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
                }
            }
        } catch (IOException _) {
            return dropped;
        }
        return dropped;
    }
}
