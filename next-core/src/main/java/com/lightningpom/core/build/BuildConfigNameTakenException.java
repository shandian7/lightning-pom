package com.lightningpom.core.build;

/** The tenant already has a build configuration with this name; the name is the handle, so a second is a clash. */
public class BuildConfigNameTakenException extends IllegalStateException {
    public BuildConfigNameTakenException(String message) {
        super(message);
    }
}
