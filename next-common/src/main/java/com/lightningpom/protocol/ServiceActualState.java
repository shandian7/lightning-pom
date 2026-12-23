package com.lightningpom.protocol;

/** What the agent's supervisor last observed. */
public enum ServiceActualState {
    STARTING,
    RUNNING,
    STOPPING,
    STOPPED,
    FAILED
}
