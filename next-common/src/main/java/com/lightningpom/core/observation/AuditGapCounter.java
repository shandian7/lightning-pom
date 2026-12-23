package com.lightningpom.core.observation;

import java.util.concurrent.atomic.AtomicLong;

/**
 * How many times this instance ran something on a customer machine but could not write its audit row.
 *
 * <p>The chain cannot see these. An event that was never appended leaves no sequence number and no head
 * behind, so every integrity check over the chain still passes with four zeros - the gap is not a broken
 * link, it is an absence. The only place the loss is still observable is the process that noticed the
 * rollback, which is why this counter is instance-local and cumulative: unlike a "most recent pass" number,
 * a lost event must never be replaced by a later, smaller one and forgotten.
 *
 * <p>What a monitor can honestly say is "this instance has lost N rows since it started". A cluster needs
 * every instance's number, and a restart resets it - both are written into the operations page's contract
 * rather than hidden behind a fleet total nobody can compute.
 */
public final class AuditGapCounter {

    private final AtomicLong gaps = new AtomicLong();

    /** One external side effect whose bookkeeping rolled back. */
    public void record() {
        gaps.incrementAndGet();
    }

    /** Gaps this instance has seen since it started. */
    public long count() {
        return gaps.get();
    }
}
