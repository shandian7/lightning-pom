package com.lightningpom.pipeline.core.build;

/**
 * A configuration still has runs, so deleting it would orphan the history those rows are. The store translates
 * the engine's refused reference into this; the route answers 409 with the sentence the operator can act on
 * (delete the runs first, or keep the configuration).
 */
public class BuildConfigHasRunsException extends RuntimeException {

    public BuildConfigHasRunsException(String message) {
        super(message);
    }
}
