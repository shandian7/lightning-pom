package com.lightningpom.observability.core.alert;

/** The current state of one rule/target pair. OK is the absence of a firing condition, not a history row. */
public enum AlertStateValue {
    OK,
    FIRING
}
