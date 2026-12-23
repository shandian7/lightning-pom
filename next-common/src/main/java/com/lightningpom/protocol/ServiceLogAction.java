package com.lightningpom.protocol;

/**
 * What an operator asked about one service's logs (M14 frame 75): the tail of the newest files, or a clear.
 * A tail names how many lines it wants; a clear names zero because there is nothing to read, and the shape
 * refuses a clear that carries a tail so one frame cannot mean two things.
 */
public enum ServiceLogAction {
    TAIL,
    CLEAR
}
