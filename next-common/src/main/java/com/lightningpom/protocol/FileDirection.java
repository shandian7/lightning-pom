package com.lightningpom.protocol;

/**
 * Which way the bytes go, named from the control plane's point of view.
 */
public enum FileDirection {

    /**
     * The control plane sends, the agent writes.
     */
    PUSH,

    /**
     * The agent reads its own file and sends it out; the control plane never writes anything.
     */
    PULL
}
