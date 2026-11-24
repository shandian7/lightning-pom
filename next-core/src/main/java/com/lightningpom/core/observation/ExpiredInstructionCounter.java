package com.lightningpom.core.observation;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * How many filed abort instructions this instance's most recent pruning pass dropped.
 *
 * <p>An instruction that ages out is an operator's request disappearing without anybody saying so. The number
 * lives here rather than in the chain: pruning rides on the next abort request, which is not something a
 * person caused, and the chain only records changes a person made. It is deliberately instance-local - a
 * cluster has no shared "who pruned last" fact, and inventing one would need a timer or a second table. So
 * what the operations page can honestly say is "this instance's last pass dropped N", not "the fleet dropped
 * N"; a reader that needs the fleet answer has to read it from every instance.
 *
 * <p>Replacing rather than accumulating is what makes the number readable: two passes two minutes apart are
 * two events, and an ever-growing total would hide which one just happened. The number is a read of a recent
 * fact, not a judgement - no ceiling is chosen here.
 */
public final class ExpiredInstructionCounter {

    private final AtomicInteger lastPass = new AtomicInteger();

    /** Records the size of the most recent prune, replacing the previous one. */
    public void record(int dropped) {
        lastPass.set(Math.max(0, dropped));
    }

    /** The size of the most recent prune, or zero when this instance has not pruned yet. */
    public int lastPass() {
        return lastPass.get();
    }
}
