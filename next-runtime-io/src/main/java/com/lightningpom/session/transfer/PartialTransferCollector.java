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
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;

/** Expired and orphaned partial-transfer cleanup extracted from {@link PartialTransfer}. */
final class PartialTransferCollector {

    private PartialTransferCollector() {}

    static int collect(Path workspace, Instant now, Set<String> keep) {
        if (!Files.isDirectory(workspace)) {
            return 0;
        }
        int discarded = 0;
        try (var entries = Files.list(workspace)) {
            for (Path entry : entries.filter(path -> {
                        Path name = path.getFileName();
                        return name != null && name.toString().endsWith(".meta");
                    })
                    .toList()) {
                Path entryName = entry.getFileName();
                String transferId = (entryName == null ? "" : entryName.toString()).replaceFirst("\\.meta$", "");
                if (keep.contains(transferId)) {
                    continue;
                }
                try {
                    PartialTransferSidecar.State state = PartialTransferSidecar.read(entry);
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
        Instant cutoff = now.minus(PartialTransfer.ORPHAN_GRACE);
        try (var entries = Files.list(workspace)) {
            for (Path entry : entries.toList()) {
                Path entryName = entry.getFileName();
                if (entryName == null) {
                    continue;
                }
                String name = entryName.toString();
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

    static Set<String> expiredTransferIds(Path workspace, Instant now) {
        if (!Files.isDirectory(workspace)) {
            return Set.of();
        }
        Set<String> expired = new HashSet<>();
        try (var entries = Files.list(workspace)) {
            for (Path entry : entries.filter(path -> {
                        Path name = path.getFileName();
                        return name != null && name.toString().endsWith(".meta");
                    })
                    .toList()) {
                try {
                    PartialTransferSidecar.State state = PartialTransferSidecar.read(entry);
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

    static Path workspaceUnder(Path dataDirectory) {
        return dataDirectory.resolve("file-partials");
    }
}
