package com.lightningpom.protocol;

/**
 * What a Swarm log stream follows: one service (the manager fans it out to its tasks) or one task.
 *
 * <p>The engine exposes the two as separate endpoints because they answer different questions: a service log is
 * what the service as a whole printed, and a task's log is what one replica on one node printed. The operator
 * picks the target; the platform never guesses one from the other.
 */
public enum SwarmLogTarget {
    SERVICE,
    TASK
}
