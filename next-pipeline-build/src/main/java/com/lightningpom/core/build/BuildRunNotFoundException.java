package com.lightningpom.core.build;

/** No run of that id in this tenant, or it belongs to another configuration. Both answer 404 the same way. */
public class BuildRunNotFoundException extends RuntimeException {

    public BuildRunNotFoundException(String message) {
        super(message);
    }
}
