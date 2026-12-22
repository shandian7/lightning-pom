package com.lightningpom.pipeline.core.build;

/** A bearer-token build trigger refusal (P2#17); the controller maps it to its own HTTP status. */
public class BuildTriggerThrottledException extends RuntimeException {

    public BuildTriggerThrottledException(String message) {
        super(message);
    }
}
