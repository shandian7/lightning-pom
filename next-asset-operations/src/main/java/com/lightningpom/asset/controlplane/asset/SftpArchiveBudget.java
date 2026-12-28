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
package com.lightningpom.asset.controlplane.asset;

import com.lightningpom.asset.core.asset.AssetFileCapacityException;
import com.lightningpom.asset.core.asset.AssetFileGateway;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The capacity rules shared by the two archive operations: how many may run at once, and how many staged bytes
 * they may hold between them.
 *
 * <p>Both are deployment numbers, not per-request ones. The slot is taken without waiting - a queued request would
 * hold a Tomcat thread for as long as somebody else's extraction runs, which converts a capacity limit into a
 * slower denial of service; refusing in microseconds tells the operator to retry, which is the truth. The byte
 * ceiling is shared because one request's staging area is not the thing that fills the control plane's disk.
 */
final class SftpArchiveBudget {

    private final Semaphore archiveSlots;
    private final AtomicLong stagedBytes = new AtomicLong();
    private final long stagingCeiling;

    SftpArchiveBudget(int maxConcurrentArchives, long stagingCeiling) {
        this.archiveSlots = new Semaphore(maxConcurrentArchives);
        this.stagingCeiling = stagingCeiling;
    }

    /**
     * Takes one archive slot without waiting.
     *
     * @param operation the word the refusal names ("extract" or "compress")
     */
    Lease begin(String operation) {
        if (!archiveSlots.tryAcquire()) {
            throw new AssetFileCapacityException("the file manager is already running the maximum number of"
                    + " archive " + operation + "s; try again when the running one finishes");
        }
        return new Lease();
    }

    /** The slot semaphore, read by the deployment's tests to prove a refusal does not queue. */
    Semaphore slots() {
        return archiveSlots;
    }

    /** The shared staged-byte counter, read by the deployment's tests to prove a finished request returns it. */
    AtomicLong stagedBytes() {
        return stagedBytes;
    }

    /**
     * One request's share of the shared staging ceiling. Every byte written under the temporary directory is
     * counted, and closing the lease returns all of them plus the slot - including when the operation failed
     * halfway, which is the case a per-request limit alone would leak.
     */
    final class Lease implements AutoCloseable {

        private final AtomicLong held = new AtomicLong();
        private final AtomicBoolean closed = new AtomicBoolean();

        void add(long bytes) {
            if (bytes <= 0 || closed.get()) {
                return;
            }
            long total = stagedBytes.addAndGet(bytes);
            if (total > stagingCeiling) {
                stagedBytes.addAndGet(-bytes);
                throw new AssetFileCapacityException("the file manager's staging area is at its " + stagingCeiling
                        + "-byte ceiling; the request was refused before it filled the disk");
            }
            held.addAndGet(bytes);
        }

        @Override
        public void close() {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            long released = held.getAndSet(0);
            if (released > 0) {
                stagedBytes.addAndGet(-released);
            }
            archiveSlots.release();
        }
    }

    /** What one compression has spent so far: entries seen and bytes staged, both bounded by the read-back rules. */
    static final class Budget {

        private long bytes;
        private int entries;

        void entry() {
            entries++;
            if (entries > AssetFileGateway.MAX_ARCHIVE_ENTRIES) {
                throw new IllegalArgumentException(
                        "the selection holds more than " + AssetFileGateway.MAX_ARCHIVE_ENTRIES + " entries");
            }
        }

        void bytes(long added) {
            bytes += added;
            if (bytes > AssetFileGateway.MAX_COMPRESS_BYTES) {
                throw new IllegalArgumentException(
                        "the selection grows past " + AssetFileGateway.MAX_COMPRESS_BYTES + " bytes");
            }
        }
    }
}
