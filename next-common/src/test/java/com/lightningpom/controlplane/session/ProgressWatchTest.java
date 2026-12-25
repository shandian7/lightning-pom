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
package com.lightningpom.controlplane.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.lightningpom.core.AgentId;
import com.lightningpom.core.TenantId;
import com.lightningpom.core.port.TransferLedger;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * How often a driver is allowed to say "these bytes arrived".
 *
 * <p>The floor is the whole subject: the row has to be worth reading while a transfer runs, and it must not
 * become a per-block log on a box that acknowledges one block every few milliseconds. Both halves are checked
 * here — that a slow transfer still gets its periodic report, and that a fast one does not write once per
 * acknowledgement — because the failure each way is invisible in a different place: too rare and the page
 * calls a healthy transfer stalled, too often and the table that exists to be glanced at becomes the busiest
 * writer in the deployment.
 */
class ProgressWatchTest {

    private static final TenantId TENANT = TenantId.STANDALONE;
    private static final Instant BASE_INSTANT = Instant.parse("2026-11-04T00:00:00Z");

    @Test
    void theFirstReportOfATransferAlwaysGoesOut() {
        Calls ledger = new Calls();
        ProgressWatch watch = new ProgressWatch(ledger);

        assertTrue(watch.reported(TENANT, "one", 1L, BASE_INSTANT));
        assertEquals(List.of("one=1@" + BASE_INSTANT), ledger.writes);
    }

    @Test
    void aReportSmallerThanTheByteFloorIsHeldBackUntilEnoughHasMoved() {
        Calls ledger = new Calls();
        ProgressWatch watch = new ProgressWatch(ledger);
        watch.reported(TENANT, "fast", 1L, BASE_INSTANT);

        // Half a second later, one kilobyte more: neither floor is met, so nothing reaches the table. A push
        // at 128 KiB blocks acks thousands of times inside this window, and each of those is this same call.
        assertFalse(watch.reported(TENANT, "fast", 1L + 1_024, BASE_INSTANT.plusMillis(500)));
        assertEquals(1, ledger.writes.size(), "the row is written on the floor, not on every acknowledgement");

        assertTrue(
                watch.reported(TENANT, "fast", ProgressWatch.MIN_BYTES + 1L, BASE_INSTANT.plusMillis(600)),
                "the byte floor trips inside the interval, because a megabyte moved");
        assertEquals(2, ledger.writes.size());
    }

    @Test
    void aSlowTrickleStillSaysSomethingOnceTheIntervalHasPassed() {
        Calls ledger = new Calls();
        ProgressWatch watch = new ProgressWatch(ledger);
        watch.reported(TENANT, "slow", 1L, BASE_INSTANT);

        assertFalse(watch.reported(TENANT, "slow", 2L, BASE_INSTANT.plusMillis(900)));
        assertTrue(
                watch.reported(TENANT, "slow", 3L, BASE_INSTANT.plusMillis(1_000)),
                "a transfer that moves one byte a second is not a stalled one, and the interval is what says so");
    }

    @Test
    void bytesGoingBackwardsAreNotAReport() {
        Calls ledger = new Calls();
        ProgressWatch watch = new ProgressWatch(ledger);
        watch.reported(TENANT, "odd", 5L << 20, BASE_INSTANT);

        assertFalse(
                watch.reported(TENANT, "odd", 1L << 20, BASE_INSTANT.plusSeconds(30)),
                "a smaller number is not progress, and the row must not be walked backwards");
        assertEquals(1, ledger.writes.size());
    }

    /**
     * The refusal is the row saying it is no longer in flight. Remembering the last report after that would
     * make every later offer skip forever on a transfer nobody is watching, so the bookkeeping is dropped with
     * the refusal — and the next offer is treated as a first one again.
     */
    @Test
    void aRefusedReportIsRetriedRatherThanRememberedAsMade() {
        Calls ledger = new Calls();
        ledger.refuse = true;
        ProgressWatch watch = new ProgressWatch(ledger);

        assertFalse(watch.reported(TENANT, "gone", 1L, BASE_INSTANT));

        ledger.refuse = false;
        assertTrue(watch.reported(TENANT, "gone", 1L, BASE_INSTANT.plusSeconds(2)));
        assertEquals(List.of("gone=1@" + BASE_INSTANT.plusSeconds(2)), ledger.writes);
    }

    /**
     * The driver's {@code finally} drops the bookkeeping, and that matters for two separate reasons: a map that
     * grew with every transfer id ever driven is the shape this project already knows is wrong, and a stale
     * floor remembered across a finished transfer would let a late offer be skipped by the watch instead of
     * answered by the row — which is the only party entitled to say "that transfer is over".
     */
    @Test
    void aLateOfferAfterTheDriverFinishedIsAnsweredByTheRowNotByStaleBookkeeping() {
        Calls ledger = new Calls();
        ProgressWatch watch = new ProgressWatch(ledger);
        watch.reported(TENANT, "first", ProgressWatch.MIN_BYTES, BASE_INSTANT);
        watch.finished("first");
        ledger.refuse = true;

        assertFalse(
                watch.reported(TENANT, "first", ProgressWatch.MIN_BYTES + 1L, BASE_INSTANT.plusMillis(100)),
                "the watch forgot the transfer, so the offer reached the ledger and the ledger refused it");
        assertFalse(
                watch.reported(TENANT, "first", ProgressWatch.MIN_BYTES + 2L, BASE_INSTANT.plusMillis(200)),
                "and it keeps reaching the ledger rather than being swallowed by a floor left behind");
    }

    /**
     * The ledger as this class meets it: writes recorded, every other question refused. A fake that answered
     * politely with defaults would let a future change call something this watch was never meant to write.
     */
    private static final class Calls implements TransferLedger {

        private final List<String> writes = new ArrayList<>();
        private boolean refuse;

        @Override
        public boolean progress(TenantId tenant, String transferId, long bytesTransferred, Instant at) {
            if (refuse) {
                return false;
            }
            writes.add(transferId + "=" + bytesTransferred + "@" + at);
            return true;
        }

        @Override
        public void opened(Transfer transfer) {
            throw new UnsupportedOperationException("this class only reports progress");
        }

        @Override
        public boolean finished(
                TenantId tenant,
                String transferId,
                State state,
                long bytesTransferred,
                Verified verified,
                String detail,
                Instant at) {
            throw new UnsupportedOperationException("this class only reports progress");
        }

        @Override
        public Optional<Transfer> find(TenantId tenant, String transferId) {
            throw new UnsupportedOperationException("this class only reports progress");
        }

        @Override
        public Optional<Transfer> findById(String transferId) {
            throw new UnsupportedOperationException("this class only reports progress");
        }

        @Override
        public boolean requestCancel(TenantId tenant, String transferId, String reason, Instant at) {
            throw new UnsupportedOperationException("this class only reports progress");
        }

        @Override
        public Optional<String> cancelRequested(TenantId tenant, String transferId) {
            throw new UnsupportedOperationException("this class only reports progress");
        }

        @Override
        public List<Transfer> recent(TenantId tenant, AgentId agent, int limit) {
            throw new UnsupportedOperationException("this class only reports progress");
        }

        @Override
        public int collect(Instant now, Duration keep) {
            throw new UnsupportedOperationException("this class only reports progress");
        }
    }
}
