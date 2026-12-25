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
package com.lightningpom.gateway.controlplane.session;

import com.lightningpom.core.TenantId;
import com.lightningpom.core.port.TransferLedger;
import com.lightningpom.protocol.FileCancel;
import com.lightningpom.protocol.MsgType;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The one place a driver looks to find out whether somebody has asked for its transfer to stop.
 *
 * <p>A cluster has several control planes and one socket. The instance that answers the operator's cancel may
 * therefore be the wrong one to send anything at all, and what it can do is leave the instruction on the shared
 * row. This is the reader of that instruction, and it exists once rather than inside each gateway because both
 * directions have to answer the same question the same way — a second copy is how "push stops promptly and pull
 * never notices" becomes true.
 *
 * <p>Reading the instruction and telling the peer are done together on purpose: the instance that recorded the
 * decision had no session to speak on, so if the driver did not send {@code FILE_CANCEL} the customer's machine
 * would keep receiving blocks and keep its partial, which is precisely what a cancel promises to end.
 *
 * <p>It looks in two places rather than one: when a step begins, and when a wait runs out its tick. The tick
 * alone would let an instruction that was already on the row before the transfer started wait a whole interval
 * for no reason; checking on every acknowledged block would cost a lookup per block to learn something that was
 * asked for once. So each transfer is read at most once per {@link #POLL_MILLIS}, whichever comes first.
 */
public final class CancelWatch {

    /**
     * How often one driver may read the ledger, and therefore how late a cancel that landed on another instance
     * can arrive: about this long, against a thirty-second reply deadline. One lookup by primary key per tick
     * per transfer in flight is the whole cost.
     */
    public static final long POLL_MILLIS = 200L;

    private final TransferLedger ledger;

    /**
     * When each transfer in flight was last read. Bounded by the transfers actually running: {@link #finished}
     * is called from the driver's {@code finally}, so an entry does not outlive its transfer — a map that grew
     * with every transfer id ever seen is the shape this project already knows is wrong.
     */
    private final Map<String, Long> lastRead = new ConcurrentHashMap<>();

    public CancelWatch(TransferLedger ledger) {
        this.ledger = ledger;
    }

    /**
     * The reason somebody asked this to stop, or empty when nobody has. When it is present the peer has been
     * told, best effort: a transport that is already gone has nothing left to be told, and the driver stops
     * either way.
     */
    public Optional<String> noticed(AgentSession session, TenantId tenant, String transferId) {
        if (!dueNow(transferId)) {
            return Optional.empty();
        }
        Optional<String> reason = ledger.cancelRequested(tenant, transferId);
        if (reason.isPresent()) {
            try {
                session.send(MsgType.FILE_CANCEL, new FileCancel(transferId, reason.get()));
            } catch (RuntimeException bestEffortFailure) {
                // swallow: the instruction stands regardless: the peer is unreachable, and the driver is stopping.

                System.getLogger(CancelWatch.class.getName())
                        .log(System.Logger.Level.WARNING, "best-effort operation failed", bestEffortFailure);
            }
        }
        return reason;
    }

    /**
     * Called when the driver is done with the transfer, however it ended. The bookkeeping is only worth
     * keeping while somebody is about to read it.
     */
    public void finished(String transferId) {
        lastRead.remove(transferId);
    }

    /**
     * True at most once per interval per transfer, and true the first time a transfer asks — an instruction
     * that was already there when the step began is honoured at once rather than after a tick.
     */
    private boolean dueNow(String transferId) {
        long now = System.nanoTime();
        Long previous = lastRead.get(transferId);
        if (previous != null && now - previous < POLL_MILLIS * 1_000_000L) {
            return false;
        }
        lastRead.put(transferId, now);
        return true;
    }
}
