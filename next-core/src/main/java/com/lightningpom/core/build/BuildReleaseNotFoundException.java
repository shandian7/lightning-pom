package com.lightningpom.core.build;

/** No release of that id in this tenant, or it belongs to another run. Both answer 404 the same way. */
public class BuildReleaseNotFoundException extends RuntimeException {

    public BuildReleaseNotFoundException(String message) {
        super(message);
    }
}
