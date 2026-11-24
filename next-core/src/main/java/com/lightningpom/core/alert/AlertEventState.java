package com.lightningpom.core.alert;

/** The two transitions an event records. Repeats are delivery concerns, not new event states. */
public enum AlertEventState {
    FIRING,
    RESOLVED
}
