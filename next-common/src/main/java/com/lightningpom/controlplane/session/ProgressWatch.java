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

import com.lightningpom.core.TenantId;
import com.lightningpom.core.port.TransferLedger;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The one place a driver says how far its bytes have got, and the only writer of that fact.
 *
 * <p>The shared row answers two questions and they need two stamps: an operator asking "is this still moving?"
 * wants the moment bytes last arrived at the peer, while the collector asking "may I forget this row?" wants the
 * moment anybody last touched it — those are deliberately different, because filing a cancel touches the row and
 * an abandoned transfer that has just been cancelled is the last thing that should start looking healthy
 * (measured on two real JVMs, 2026-11-04: before this split, pressing cancel made the stalled count drop to
 * zero). Only this class moves the progress stamp.
 *
 * <p>It writes on a floor rather than on every acknowledgement. A push runs one acknowledgement per block, and
 * at 128 KiB blocks a large file produces thousands of them per second, so "report each one" would turn a
 * shared table into a per-block log — a write per block buys a reading that is already satisfied by the next
 * one. So a report goes out when the bytes have advanced by {@link #MIN_BYTES} or when {@link #MIN_INTERVAL}
 * has passed since the last report, whichever comes first, and the first report of a transfer always goes out.
 * A small transfer may therefore never report at all and still close with the right numbers: the floor bounds
 * how late the row can be, not whether it ends correct.
 */
public final class ProgressWatch {

    /**
     * How much movement is worth a write on its own. Chosen against the row's purpose: an operator reading
     * this page is asking "is it stuck", and one megabyte of difference is not the resolution they act on.
     */
    public static final long MIN_BYTES = 1L << 20;

    /**
     * How long a transfer may go without a report while it is moving at all — the bound on how stale the
     * progress stamp can be for a slow transfer, and therefore on how early a healthy one could be counted as
     * stalled by a threshold shorter than this.
     */
    public static final Duration MIN_INTERVAL = Duration.ofSeconds(1);

    private final TransferLedger ledger;

    /**
     * Per transfer in flight: what was last reported, and when. Cleared by {@link #finished}, so the map is
     * bounded by the transfers actually running rather than by every id that has been driven.
     */
    private final Map<String, Report> last = new ConcurrentHashMap<>();

    public ProgressWatch(TransferLedger ledger) {
        this.ledger = ledger;
    }

    /**
     * Offers the bytes the peer has acknowledged. Returns whether a write went out, which is what a caller
     * asserts against; the row itself refuses anything that is no longer in flight, so a late report after a
     * cancel or a terminal cannot rewrite history.
     */
    public boolean reported(TenantId tenant, String transferId, long bytesTransferred, Instant at) {
        Report previous = last.get(transferId);
        if (previous != null) {
            boolean movedEnough = bytesTransferred - previous.bytes() >= MIN_BYTES;
            boolean oldEnough = !at.isBefore(previous.at().plus(MIN_INTERVAL));
            if (bytesTransferred <= previous.bytes() || !(movedEnough || oldEnough)) {
                return false;
            }
        }
        if (!ledger.progress(tenant, transferId, bytesTransferred, at)) {
            // The row is gone or already terminal. Forgetting the report is right: nothing may move this
            // transfer's progress stamp again, and remembering it would only make the next offer skip.
            last.remove(transferId);
            return false;
        }
        last.put(transferId, new Report(bytesTransferred, at));
        return true;
    }

    /**
     * Called from the driver's {@code finally}, together with {@link CancelWatch#finished}.
     */
    public void finished(String transferId) {
        last.remove(transferId);
    }

    private record Report(long bytes, Instant at) {}
}
