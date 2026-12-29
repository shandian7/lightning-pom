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
        if (Files.isDirectory(pulls) && !collectDelivered(pulls, delivering, stillInFlight, delivered)) {
            return new SpoolLeftovers(delivered, List.of());
        }
        return new SpoolLeftovers(delivered, abandoned(directory, receiving, stillInFlight, now));
    }

    private static boolean collectDelivered(
            Path pulls,
            Set<Path> delivering,
            Predicate<String> stillInFlight,
            List<SpoolLeftovers.Delivered> delivered) {
        try (var entries = Files.list(pulls)) {
            for (Path file : entries.toList()) {
                Path fileName = file.getFileName();
                if (fileName == null || !Files.isRegularFile(file) || delivering.contains(file)) {
                    continue;
                }
                String transferId = fileName.toString();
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
            return true;
        } catch (IOException _) {
            return false;
        }
    }

    private static List<String> abandoned(
            Path directory, Set<String> receiving, Predicate<String> stillInFlight, Instant now) {
        List<String> out = new ArrayList<>();
        for (String transferId : PartialTransfer.expiredTransferIds(directory, now)) {
            // The same protection discardExpired gives the file: a transfer this instance is still receiving
            // has outlived its sidecar's deadline, not the transfer. Reporting it abandoned would close a live
            // row FAILED while its driver keeps writing, and the finish that follows would find no row to close.
            if (!receiving.contains(transferId) && stillInFlight.test(transferId)) {
                out.add(transferId);
            }
        }
        return out;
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
