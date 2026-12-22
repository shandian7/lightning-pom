package com.lightningpom.core.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * The count of audit rows this instance lost.
 *
 * <p>Cumulative and never replaced: a later, smaller number must not erase an earlier loss, which is why the
 * operations page can say "this instance has lost N since it started" and nothing more.
 */
class AuditGapCounterTest {

    @Test
    void countsEveryLossAndStartsAtZero() {
        AuditGapCounter gaps = new AuditGapCounter();
        assertEquals(0, gaps.count());
        gaps.record();
        gaps.record();
        assertEquals(2, gaps.count());
    }
}
