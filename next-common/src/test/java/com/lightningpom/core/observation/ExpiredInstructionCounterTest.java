package com.lightningpom.core.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * How many abort instructions the most recent prune dropped.
 *
 * <p>Replacing rather than accumulating is what makes the number readable - two passes are two events, and a
 * total would hide which one just happened. A negative count is not a thing a pass can report, so it reads as
 * zero rather than as a hole in the arithmetic.
 */
class ExpiredInstructionCounterTest {

    @Test
    void reportsTheLastPassAndReplacesItWithTheNextOne() {
        ExpiredInstructionCounter counter = new ExpiredInstructionCounter();
        assertEquals(0, counter.lastPass());

        counter.record(3);
        assertEquals(3, counter.lastPass());

        counter.record(1);
        assertEquals(1, counter.lastPass());
    }

    @Test
    void treatsANegativeCountAsNoDrops() {
        ExpiredInstructionCounter counter = new ExpiredInstructionCounter();
        counter.record(-5);
        assertEquals(0, counter.lastPass());
    }
}
