package com.lightningpom.protocol;

/**
 * The three lists a Swarm read face offers.
 *
 * <p>One request frame carries this instead of three request frames: the resource is data, not a different
 * conversation, and the answer still has its own typed frame so neither end has to guess what a payload holds.
 * Codes are append-only; adding a resource is a new constant, not a new number.
 */
public enum SwarmResource {
    NODES,
    SERVICES,
    TASKS
}
